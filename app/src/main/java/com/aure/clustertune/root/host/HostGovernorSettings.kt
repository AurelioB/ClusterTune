package com.aure.clustertune.root.host

import android.os.Process
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

internal val governorNamePattern = Regex("[A-Za-z0-9_-]{1,64}")

internal fun parseHostGovernors(raw: String?): List<String> = raw.orEmpty().split(Regex("\\s+"))
    .filter { governorNamePattern.matches(it) }.distinct().take(64)

internal fun validateHostProfileControls(capabilities: HostCapabilities, request: ApplyRequest, ceilings: List<Long>) {
    require(request.cpuMin.isEmpty() || request.cpuMin.size == capabilities.cpus.size) { "CPU minimum count mismatch" }
    require(request.cpuGovernors.isEmpty() || request.cpuGovernors.size == capabilities.cpus.size) { "CPU governor count mismatch" }
    require(!request.maximumsOnly || (request.cpuMin.all { it == null } && request.cpuGovernors.all { it == null } && request.gpuGovernor == null)) {
        "Auto Tune maximum-only requests cannot change minimums or governors"
    }
    capabilities.cpus.forEachIndexed { index, cpu ->
        request.cpuMin.getOrNull(index)?.let { minimum ->
            require(minimum > 0 && minimum <= ceilings[index] && minimum in (cpu.minimumCandidates + cpu.supportedFrequencies)) {
                "unsupported minimum or minimum exceeds maximum for ${cpu.id}"
            }
        }
        request.cpuGovernors.getOrNull(index)?.let { governor ->
            require(cpu.governorPath != null && governorNamePattern.matches(governor) && governor in cpu.availableGovernors) {
                "unsupported CPU governor for ${cpu.id}: $governor"
            }
        }
    }
    request.gpuGovernor?.let { governor ->
        require(capabilities.gpu?.let { it.governorPath != null && governorNamePattern.matches(governor) && governor in it.availableGovernors } == true) {
            "unsupported GPU governor: $governor"
        }
    }
}

internal data class OwnedGovernor(val id: String, val original: String, val applied: String, val mode: Int)
internal data class GovernorRecord(val bootId: String, val nodes: List<OwnedGovernor>)
internal interface GovernorSettingsStore {
    fun load(): GovernorRecord?
    fun save(record: GovernorRecord)
}

/** A separate root-private journal also covers an interrupted governor write or a killed host. */
internal class FileGovernorSettingsStore(private val directory: File) : GovernorSettingsStore, AutoCloseable {
    private val file = RandomAccessFile(File(directory, "lock"), "rw")
    private val lock = try { checkNotNull(file.channel.tryLock()) { "another host owns governor settings" } }
        catch (failure: Throwable) { file.close(); throw failure }

    override fun load(): GovernorRecord? {
        val journal = File(directory, "governors.properties")
        if (!journal.exists()) return null
        require(journal.length() <= 32_768) { "invalid governor journal size" }
        val p = Properties().apply { journal.inputStream().use(::load) }
        require(p.getProperty("version") == "1") { "unknown governor journal format" }
        val count = p.getProperty("count").toInt()
        require(count in 0..65) { "invalid governor count" }
        return GovernorRecord(requireNotNull(p.getProperty("boot")), (0 until count).map { i ->
            OwnedGovernor(requireNotNull(p.getProperty("id.$i")), requireNotNull(p.getProperty("original.$i")),
                requireNotNull(p.getProperty("applied.$i")), p.getProperty("mode.$i").toInt())
        })
    }

    override fun save(record: GovernorRecord) {
        val p = Properties().apply {
            setProperty("version", "1"); setProperty("boot", record.bootId); setProperty("count", record.nodes.size.toString())
            record.nodes.forEachIndexed { i, node ->
                setProperty("id.$i", node.id); setProperty("original.$i", node.original)
                setProperty("applied.$i", node.applied); setProperty("mode.$i", node.mode.toString())
            }
        }
        val temporary = File(directory, "governors.tmp")
        FileOutputStream(temporary).use { output -> p.store(output, "ClusterTune governor ownership"); output.fd.sync() }
        Files.move(temporary.toPath(), File(directory, "governors.properties").toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
    override fun close() { lock.release(); file.close() }
}

/** Applies governors on existing profile events only; unspecified governors release our override. */
class HostGovernorSettings internal constructor(
    private val fs: HostFilesystem,
    private val store: GovernorSettingsStore,
    private val bootId: String,
) : AutoCloseable {
    private val owned = linkedMapOf<String, OwnedGovernor>()
    private var recovered = false
    private fun paths(capabilities: HostCapabilities): Map<String, String> = buildMap {
        capabilities.cpus.forEach { cpu -> cpu.governorPath?.let { put(cpu.id, it) } }
        capabilities.gpu?.let { gpu -> gpu.governorPath?.let { put("gpu:${gpu.id}", it) } }
    }
    private fun persist() = store.save(GovernorRecord(bootId, owned.values.toList()))

    @Synchronized
    fun recoverOrThrow(capabilities: HostCapabilities) {
        if (recovered) return
        store.load()?.takeIf { it.bootId == bootId }?.let { record ->
            val allowed = paths(capabilities)
            require(record.nodes.map { it.id }.distinct().size == record.nodes.size)
            record.nodes.forEach { node ->
                require(node.id in allowed && governorNamePattern.matches(node.original) && governorNamePattern.matches(node.applied) && node.mode in 0..511) {
                    "invalid governor recovery record"
                }
                owned[node.id] = node
            }
        }
        releaseOrThrow(capabilities)
        persist()
        recovered = true
    }

    @Synchronized
    fun applyOrThrow(engine: HostApplyEngine, minimums: HostMinimumProtection?, capabilities: HostCapabilities, request: ApplyRequest) {
        recoverOrThrow(capabilities)
        engine.validateProfileTargets(capabilities, request) // All domains validated before mutation.
        if (request.maximumsOnly) {
            HostProfileApplyDispatcher.applyOrThrow(engine, capabilities, request)
            return
        }
        val allowed = paths(capabilities)
        val desired = buildMap<String, String> {
            capabilities.cpus.forEachIndexed { index, cpu -> request.cpuGovernors.getOrNull(index)?.let { put(cpu.id, it) } }
            capabilities.gpu?.let { gpu -> request.gpuGovernor?.let { put("gpu:${gpu.id}", it) } }
        }
        if (desired.isEmpty() && owned.isEmpty()) {
            if (minimums != null) minimums.applyOrThrow(engine, capabilities, request)
            else HostProfileApplyDispatcher.applyOrThrow(engine, capabilities, request)
            return
        }
        val previous = owned.toMap()
        data class Change(val id: String, val path: String, val before: String, val target: String, val mode: Int)
        val changes = (desired.keys + owned.keys).mapNotNull { id ->
            val path = allowed[id] ?: error("governor disappeared for $id")
            val current = fs.read(path)?.trim() ?: error("cannot read governor for $id")
            val mode = fs.mode(path) ?: error("cannot read governor permissions for $id")
            val node = owned[id]
            if (id !in desired && node != null && (current != node.applied || mode !in setOf(node.mode, node.mode or 0x80))) {
                // Another owner changed the governor: preserve it instead of replaying our baseline.
                owned.remove(id)
                null
            } else {
                require(governorNamePattern.matches(current) && mode and 0x92 != 0) { "governor is not writable for $id" }
                Change(id, path, current, desired[id] ?: node!!.original, mode)
            }
        }
        val attempted = mutableListOf<Change>()
        try {
            changes.forEach { change ->
                val original = owned[change.id]
                owned[change.id] = OwnedGovernor(change.id, original?.original ?: change.before, change.target, original?.mode ?: change.mode)
                persist() // Write-ahead ownership before a command may run.
                attempted += change
                check(fs.mutate(listOf(HostMutation.Chmod(change.path, change.mode or 0x80),
                    HostMutation.WriteName(change.path, change.target), HostMutation.Chmod(change.path, change.mode)))) {
                    "cannot set governor for ${change.id}: ${fs.lastMutationError()}"
                }
                check(fs.read(change.path)?.trim() == change.target && fs.mode(change.path) == change.mode) { "governor verification failed for ${change.id}" }
            }
            val frequencyRequest = request.copy(cpuGovernors = emptyList(), gpuGovernor = null)
            if (minimums != null) minimums.applyOrThrow(engine, capabilities, frequencyRequest)
            else HostProfileApplyDispatcher.applyOrThrow(engine, capabilities, frequencyRequest)
        } catch (failure: Throwable) {
            val rollback = runCatching {
                attempted.asReversed().forEach { change ->
                    check(fs.read(change.path)?.trim() in setOf(change.target, change.before) && fs.mode(change.path) in setOf(change.mode, change.mode or 0x80)) {
                        "external governor change during rollback for ${change.id}"
                    }
                    check(fs.mutate(listOf(HostMutation.Chmod(change.path, change.mode or 0x80),
                        HostMutation.WriteName(change.path, change.before), HostMutation.Chmod(change.path, change.mode)))) { "governor rollback failed for ${change.id}" }
                    check(fs.read(change.path)?.trim() == change.before && fs.mode(change.path) == change.mode) { "governor rollback verification failed for ${change.id}" }
                }
                owned.clear(); owned.putAll(previous); persist()
            }
            val original = failure as? HostApplyFailure
            throw HostApplyFailure(if (rollback.isFailure) HostApplyPhase.ROLLBACK else original?.phase ?: HostApplyPhase.MUTATION,
                attempted.isNotEmpty() || original?.mutationStarted == true,
                rollback.isSuccess && (original?.rollbackComplete != false), original?.indeterminate ?: false,
                "Governor/profile update failed: ${failure.message}" + (rollback.exceptionOrNull()?.let { "; ${it.message}" } ?: ""), failure)
        }
        owned.keys.retainAll(desired.keys)
        persist()
    }

    @Synchronized
    fun releaseOrThrow(capabilities: HostCapabilities) {
        val allowed = paths(capabilities)
        owned.toMap().forEach { (id, node) ->
            val path = allowed[id] ?: error("governor disappeared for $id")
            if (fs.read(path)?.trim() == node.applied && fs.mode(path) in setOf(node.mode, node.mode or 0x80)) {
                check(fs.mutate(listOf(HostMutation.Chmod(path, node.mode or 0x80),
                    HostMutation.WriteName(path, node.original), HostMutation.Chmod(path, node.mode)))) { "governor recovery pending for $id" }
                check(fs.read(path)?.trim() == node.original && fs.mode(path) == node.mode) { "governor recovery verification failed for $id" }
            }
            owned.remove(id)
            persist()
        }
    }

    override fun close() { (store as? AutoCloseable)?.close() }

    companion object {
        @JvmStatic fun createIfSupported(fs: HostFilesystem, ownerUid: Int): HostGovernorSettings? {
            if (Process.myUid() != 0) return null
            val directory = File("/data/local/tmp/clustertune-governors-$ownerUid")
            if (!directory.exists()) Os.mkdir(directory.path, 448)
            val stat = Os.lstat(directory.path)
            check(stat.st_uid == 0 && stat.st_mode and 0xf000 == 0x4000 && stat.st_mode and 511 == 448) { "untrusted governor recovery directory" }
            return HostGovernorSettings(fs, FileGovernorSettingsStore(directory),
                requireNotNull(fs.read("/proc/sys/kernel/random/boot_id")))
        }
    }
}
