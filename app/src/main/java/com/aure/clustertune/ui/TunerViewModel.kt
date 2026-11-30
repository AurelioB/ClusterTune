package com.aure.clustertune.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.aure.clustertune.api.ADB_LABEL
import com.aure.clustertune.api.ADB_PACKAGE
import com.aure.clustertune.api.AccessDecision
import com.aure.clustertune.api.AppAccessStore
import com.aure.clustertune.autotune.AdaptiveTuneRuntime
import com.aure.clustertune.data.InstalledAppRepository
import com.aure.clustertune.data.PerformanceRepository
import com.aure.clustertune.data.SettingsStorage
import com.aure.clustertune.model.AppColorSource
import com.aure.clustertune.model.AppProfileAssignment
import com.aure.clustertune.model.AppSettings
import com.aure.clustertune.model.InstalledAppInfo
import com.aure.clustertune.model.AppAccessItem
import com.aure.clustertune.model.HistoryEventType
import com.aure.clustertune.model.ProfileControls
import com.aure.clustertune.model.PerformanceProfile
import com.aure.clustertune.model.ProfileStateResolver
import com.aure.clustertune.model.ProfileSource
import com.aure.clustertune.model.TileInteractionBehavior
import com.aure.clustertune.model.TunerState
import com.aure.clustertune.root.PrivilegedExecutionResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.atomic.AtomicLong

class TunerViewModel(
    private val repository: PerformanceRepository,
    private val settingsStorage: SettingsStorage,
    private val privilegedExecutionResolver: PrivilegedExecutionResolver,
    private val installedAppRepository: InstalledAppRepository,
    private val appAccessStore: AppAccessStore,
) : ViewModel() {

    private val edits = MutableStateFlow<Map<Int, Int>>(emptyMap())
    private val gpuEdit = MutableStateFlow<Int?>(null)
    private val transientMessage = MutableStateFlow<String?>(null)
    private val transientError = MutableStateFlow<String?>(null)
    private val installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    private val recentApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    private val applyingProfile = MutableStateFlow<String?>(null)
    private val applyingToken = AtomicLong(0L)
    private val applyingLock = Any()
    private var currentApplyingToken: Long? = null

    val applyingProfileId: StateFlow<String?> = applyingProfile

    /** Starts a transient UI-only apply indicator. The token prevents stale completions clearing newer work. */
    fun beginApplyingProfile(profileId: String): Long {
        synchronized(applyingLock) {
            val token = applyingToken.incrementAndGet()
            currentApplyingToken = token
            applyingProfile.value = profileId
            return token
        }
    }

    fun finishApplyingProfile(token: Long) {
        synchronized(applyingLock) {
            if (currentApplyingToken == token) {
                currentApplyingToken = null
                applyingProfile.value = null
            }
        }
    }

    private val repositoryState = combine(
        repository.observeState(),
        AdaptiveTuneRuntime.state,
    ) { repositoryState, autoTuneRuntime ->
        repositoryState.copy(autoTuneRuntime = autoTuneRuntime)
    }

    val state: StateFlow<TunerState> = combine(
        repositoryState,
        edits,
        gpuEdit,
        transientMessage,
        transientError,
    ) { repoState, localEdits, localGpuEdit, message, error ->
        ProfileStateResolver.resolve(
            repoState.copy(
                statusMessage = message,
                errorMessage = error,
                currentGpuMaxFrequencyHz = localGpuEdit ?: repoState.currentGpuMaxFrequencyHz,
            ),
            currentValues = repoState.currentValues + localEdits,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = TunerState(),
    )

    val settings: StateFlow<AppSettings> = settingsStorage.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppSettings(),
    )

    val launchableApps: StateFlow<List<InstalledAppInfo>> = installedApps.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    /** ADB first (listed before it ever asks, so it can be allowed in advance), then the apps that asked. */
    val appAccess: StateFlow<List<AppAccessItem>> = appAccessStore.entries
        .map { entries ->
            val adb = entries.firstOrNull { it.packageName == ADB_PACKAGE }
            val adbItem = AppAccessItem(
                packageName = ADB_PACKAGE,
                label = ADB_LABEL,
                icon = null,
                allowed = adb?.decision == AccessDecision.ALLOWED,
                lastUsedAtMillis = adb?.lastUsedAtMillis,
                isAdb = true,
                decided = adb != null,
            )
            listOf(adbItem) + entries.filter { it.packageName != ADB_PACKAGE }.map { entry ->
                AppAccessItem(
                    packageName = entry.packageName,
                    label = entry.label,
                    icon = installedAppRepository.loadIcon(entry.packageName),
                    allowed = entry.decision == AccessDecision.ALLOWED,
                    lastUsedAtMillis = entry.lastUsedAtMillis,
                )
            }
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setAppAccess(item: AppAccessItem, allowed: Boolean) {
        viewModelScope.launch {
            appAccessStore.decide(item.packageName, item.label, if (allowed) AccessDecision.ALLOWED else AccessDecision.DENIED)
            repository.historyLogger.record(HistoryEventType.SERVICE, if (allowed) "App access allowed" else "App access denied",
                "${item.label} (${item.packageName})")
        }
    }

    /** Forgets the app: it is asked again next time, and its existing plugin actions stop working. */
    fun removeAppAccess(item: AppAccessItem) {
        viewModelScope.launch {
            appAccessStore.remove(item.packageName)
            repository.historyLogger.record(HistoryEventType.SERVICE, "App access removed", "${item.label} (${item.packageName})")
        }
    }

    val recentActiveApps: StateFlow<List<InstalledAppInfo>> = recentApps.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    init {
        refreshInstalledApps()
    }

    fun refreshInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            installedApps.value = installedAppRepository.listLaunchableApps()
            recentApps.value = installedAppRepository.listRecentActiveApps()
        }
    }

    fun applyProfile(profile: PerformanceProfile, onApplied: (() -> Unit)? = null) {
        transientMessage.value = null
        transientError.value = null
        val manualRequestToken = PerformanceRepository.allocateManualRequestToken()
        val applyingUiToken = beginApplyingProfile(profile.id)
        viewModelScope.launch {
            try {
                val snapshot = state.value
                val result = repository.applyValues(
                    policies = snapshot.policies,
                    selectedValues = profile.maxFrequencies,
                    gpuPolicy = snapshot.gpuPolicy,
                    selectedGpuMaxFrequencyHz = profile.gpuMaxFrequencyHz,
                    controls = profile.controls,
                    isReset = profile.id == ProfileStateResolver.STOCK_PROFILE_ID,
                    appliedDisplayProfileId = profile.id,
                    manualRequestToken = manualRequestToken,
                    onHardwareApplied = {
                        if (!PerformanceRepository.isManualRequestCurrent(manualRequestToken)) return@applyValues
                        edits.value = emptyMap()
                        gpuEdit.value = null
                        transientMessage.value = buildAppliedMessage(profile, it.commandOutput)
                        transientError.value = null
                        finishApplyingProfile(applyingUiToken)
                    },
                )
                result.onSuccess {
                    if (!PerformanceRepository.isManualRequestCurrent(manualRequestToken)) return@onSuccess
                    repository.logProfileSwitch(
                        profileId = profile.id,
                        profileName = profile.name,
                        trigger = "Manual apply from Profiles tab",
                    )
                    onApplied?.invoke()
                }.onFailure {
                    if (it !is PerformanceRepository.SupersededManualApplyException &&
                        PerformanceRepository.isManualRequestCurrent(manualRequestToken)) {
                        Log.e(TAG, "Profile apply failed for ${profile.id}: ${it.message}", it)
                        transientError.value = it.message ?: "Failed to apply profile"
                    }
                }
            } finally {
                finishApplyingProfile(applyingUiToken)
            }
        }
    }

    /** Discards values staged by a compact tuner without changing the applied state. */
    fun discardEdits() {
        edits.value = emptyMap()
        gpuEdit.value = null
        transientMessage.value = null
        transientError.value = null
    }

    fun consumeStatusMessage() {
        transientMessage.value = null
    }

    fun consumeErrorMessage() {
        transientError.value = null
    }

    fun applyCurrent(state: TunerState, onApplied: (String) -> Unit = {}) {
        transientMessage.value = null
        transientError.value = null
        val manualRequestToken = PerformanceRepository.allocateManualRequestToken()

        viewModelScope.launch {
            val appliedProfile = ProfileStateResolver.preferredProfileForCurrentValues(state)
            val applyResult = repository.applyValues(
                policies = state.policies,
                selectedValues = state.currentValues,
                gpuPolicy = state.gpuPolicy,
                selectedGpuMaxFrequencyHz = state.currentGpuMaxFrequencyHz,
                controls = state.currentControls,
                isReset = appliedProfile?.id == ProfileStateResolver.STOCK_PROFILE_ID,
                appliedDisplayProfileId = appliedProfile?.id ?: ProfileStateResolver.MANUAL_PROFILE_ID,
                manualRequestToken = manualRequestToken,
                onHardwareApplied = { outcome ->
                    if (!PerformanceRepository.isManualRequestCurrent(manualRequestToken)) return@applyValues
                    edits.value = emptyMap()
                    gpuEdit.value = null
                    transientMessage.value = if (outcome.verificationPassed) {
                        buildAppliedMessage(appliedProfile, outcome.commandOutput)
                    } else {
                        buildVerificationFailureMessage(state, outcome.actualValues, outcome.commandOutput)
                    }
                    transientError.value = null
                },
            )
            if (applyResult.isFailure) {
                val throwable = applyResult.exceptionOrNull() ?: return@launch
                if (throwable !is PerformanceRepository.SupersededManualApplyException &&
                    PerformanceRepository.isManualRequestCurrent(manualRequestToken)) {
                    transientError.value = throwable.message ?: "Failed to apply limits"
                }
            }
            if (applyResult.isSuccess) {
                if (!PerformanceRepository.isManualRequestCurrent(manualRequestToken)) return@launch
                repository.logProfileSwitch(
                    profileId = appliedProfile?.id ?: ProfileStateResolver.MANUAL_PROFILE_ID,
                    profileName = appliedProfile?.name ?: "Manual",
                    trigger = "Manual apply from Profiles tab",
                )
                onApplied(appliedProfile?.name ?: "Custom values")
            }
        }
    }

    fun createUserProfile(name: String, state: TunerState) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) {
            transientError.value = "Profile name is required"
            return
        }
        viewModelScope.launch {
            if (hasDuplicateProfileName(trimmedName, excludedId = null, state = state)) {
                transientError.value = "Profile name already exists"
                return@launch
            }
            repository.createUserProfile(trimmedName, state.currentValues, state.currentGpuMaxFrequencyHz, state.currentControls)
            transientMessage.value = "Saved profile \"$trimmedName\""
            transientError.value = null
        }
    }

    fun updateProfile(profileId: String, name: String, state: TunerState) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) {
            transientError.value = "Profile name is required"
            return
        }
        viewModelScope.launch {
            if (hasDuplicateProfileName(trimmedName, excludedId = profileId, state = state)) {
                transientError.value = "Profile name already exists"
                return@launch
            }
            repository.updateProfile(profileId, trimmedName, state.currentValues, state.currentGpuMaxFrequencyHz, state.currentControls)
            transientMessage.value = "Updated profile \"$trimmedName\""
            transientError.value = null
        }
    }

    fun deleteProfile(profileId: String) {
        viewModelScope.launch {
            repository.deleteProfile(profileId)
            transientMessage.value = "Deleted profile"
            transientError.value = null
        }
    }

    fun saveAppProfileAssignment(
        packageName: String,
        appLabel: String,
        profileId: String?,
        customMaxFrequencies: Map<Int, Int> = emptyMap(),
        customGpuMaxFrequencyHz: Int? = null,
        autoTuneTargetFps: Int? = null,
        customControls: ProfileControls = ProfileControls(),
    ) {
        viewModelScope.launch {
            repository.saveAppProfileAssignment(
                AppProfileAssignment(
                    packageName = packageName,
                    appLabel = appLabel,
                    profileId = profileId,
                    customMaxFrequencies = customMaxFrequencies,
                    customGpuMaxFrequencyHz = customGpuMaxFrequencyHz,
                    autoTuneTargetFps = autoTuneTargetFps,
                    customControls = customControls,
                ),
            )
            transientMessage.value = "Saved app profile for $appLabel"
            transientError.value = null
        }
    }

    suspend fun saveAppProfileAssignmentAwait(
        packageName: String,
        appLabel: String,
        profileId: String?,
        customMaxFrequencies: Map<Int, Int> = emptyMap(),
        customGpuMaxFrequencyHz: Int? = null,
        autoTuneTargetFps: Int? = null,
        customControls: ProfileControls = ProfileControls(),
    ) {
        repository.saveAppProfileAssignment(
            AppProfileAssignment(
                packageName = packageName,
                appLabel = appLabel,
                profileId = profileId,
                customMaxFrequencies = customMaxFrequencies,
                customGpuMaxFrequencyHz = customGpuMaxFrequencyHz,
                autoTuneTargetFps = autoTuneTargetFps,
                customControls = customControls,
            ),
        )
    }

    suspend fun deleteAppProfileAssignmentAwait(packageName: String) {
        repository.deleteAppProfileAssignment(packageName)
    }

    fun deleteAppProfileAssignment(packageName: String) {
        viewModelScope.launch {
            repository.deleteAppProfileAssignment(packageName)
            transientMessage.value = "Deleted app profile"
            transientError.value = null
        }
    }

    fun moveProfile(profileId: String, offset: Int) {
        viewModelScope.launch {
            repository.moveProfile(profileId, offset)
        }
    }

    fun resetProfilesToDefault() {
        viewModelScope.launch {
            repository.resetProfilesToDefault()
            transientMessage.value = "Restored bundled profiles and removed custom profiles"
            transientError.value = null
        }
    }

    suspend fun exportProfilesJson(): String {
        return repository.exportProfilesJson()
    }

    suspend fun importProfilesJson(rawJson: String): Int {
        val importedCount = repository.importProfilesJson(rawJson)
        transientMessage.value = if (importedCount == 1) {
            "Imported 1 profile"
        } else {
            "Imported $importedCount profiles"
        }
        transientError.value = null
        return importedCount
    }

    fun setTileTapBehavior(behavior: TileInteractionBehavior, onSaved: () -> Unit = {}) {
        viewModelScope.launch {
            settingsStorage.persistTileTapBehavior(behavior)
            onSaved()
        }
    }

    fun setApplyLastProfileOnBoot(enabled: Boolean) {
        viewModelScope.launch {
            settingsStorage.persistApplyLastProfileOnBoot(enabled)
        }
    }

    fun configureSleepProfile(enabled: Boolean, profileId: String?, onSaved: () -> Unit = {}) {
        viewModelScope.launch {
            settingsStorage.persistSleepProfile(enabled, profileId)
            onSaved()
        }
    }

    fun setSleepProfile(profileId: String?) {
        viewModelScope.launch {
            settingsStorage.persistSleepProfileId(profileId)
        }
    }

    fun setColorSource(colorSource: AppColorSource) {
        viewModelScope.launch {
            settingsStorage.persistColorSource(colorSource)
        }
    }

    fun setAccentColor(accentColor: Int) {
        viewModelScope.launch {
            settingsStorage.persistPresetAccentColor(accentColor)
        }
    }

    fun setCustomAccentColor(accentColor: Int) {
        viewModelScope.launch {
            settingsStorage.persistCustomAccentColor(accentColor)
        }
    }

    fun setAutoTuneEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsStorage.persistAutoTuneEnabled(enabled) }
    }

    fun setAutomaticUpdateChecksEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsStorage.persistAutomaticUpdateChecksEnabled(enabled)
        }
    }

    fun setUpdateCheckIntervalDays(days: Int) {
        viewModelScope.launch {
            settingsStorage.persistUpdateCheckIntervalDays(days)
        }
    }

    fun setIncludePrereleaseUpdates(enabled: Boolean) {
        viewModelScope.launch {
            settingsStorage.persistIncludePrereleaseUpdates(enabled)
        }
    }

    fun setDisplayFrequenciesAsPercent(enabled: Boolean) {
        viewModelScope.launch {
            settingsStorage.persistDisplayFrequenciesAsPercent(enabled)
        }
    }

    fun setLeftEdgeProfilePickerEnabled(enabled: Boolean, onSaved: () -> Unit = {}) {
        viewModelScope.launch {
            settingsStorage.persistLeftEdgeProfilePickerEnabled(enabled)
            onSaved()
        }
    }

    fun setEdgeHandleHeightDp(heightDp: Int) {
        viewModelScope.launch {
            settingsStorage.persistEdgeHandleHeightDp(heightDp)
        }
    }

    fun setEdgeHandleThicknessDp(thicknessDp: Int) {
        viewModelScope.launch {
            settingsStorage.persistEdgeHandleThicknessDp(thicknessDp)
        }
    }

    fun setEdgeHandleVerticalPositionPercent(positionPercent: Int) {
        viewModelScope.launch {
            settingsStorage.persistEdgeHandleVerticalPositionPercent(positionPercent)
        }
    }

    fun setEdgeHandleOpacityPercent(opacityPercent: Int) {
        viewModelScope.launch {
            settingsStorage.persistEdgeHandleOpacityPercent(opacityPercent)
        }
    }

    fun setProfileSwitchToastsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsStorage.persistProfileSwitchToastsEnabled(enabled)
        }
    }

    fun setProfileSwitchHistoryLimit(limit: Int) {
        viewModelScope.launch {
            settingsStorage.persistProfileSwitchHistoryLimit(limit)
            repository.trimProfileSwitchHistory(limit)
        }
    }

    fun setPrivilegedExecutionMethod(methodId: String?) {
        viewModelScope.launch {
            privilegedExecutionResolver.setConfiguredMethodId(methodId)
            settingsStorage.persistPrivilegedExecutionMethodId(methodId)
            transientMessage.value = methodId
                ?.let { "Privileged method set to ${formatExecutionMethod(it)}" }
                ?: "Privileged method set to automatic"
            transientError.value = null
        }
    }

    fun autoDetectPrivilegedExecutionMethod() {
        viewModelScope.launch {
            val methodId = privilegedExecutionResolver.autoDetectBestMethod(forceReprobe = true)
            settingsStorage.persistPrivilegedExecutionMethodId(methodId)
            transientMessage.value = methodId
                ?.let { "Using ${formatExecutionMethod(it)}" }
                ?: "No privileged execution method is available"
            transientError.value = null
        }
    }

    fun refreshLiveState() {
        repository.refreshLiveValues()
    }

    private fun hasDuplicateProfileName(
        name: String,
        excludedId: String?,
        state: TunerState,
    ): Boolean {
        return state.displayProfiles
            .filter { profile -> profile.source != ProfileSource.VIRTUAL }
            .any { profile ->
                profile.id != excludedId && profile.name.equals(name, ignoreCase = true)
            }
    }

    private fun buildAppliedMessage(
        appliedProfile: PerformanceProfile?,
        commandOutput: String?,
    ): String {
        return appliedProfile?.name ?: "Custom values"
    }

    private fun buildVerificationFailureMessage(
        state: TunerState,
        actualValues: Map<Int, Int>,
        commandOutput: String?,
    ): String {
        val summary = state.policies.joinToString(", ") { policy ->
            val requested = state.currentValues[policy.id] ?: policy.currentMaxFreq
            val actual = actualValues[policy.id] ?: policy.currentMaxFreq
            "C${policy.id} requested ${formatFrequency(requested, policy = policy, displayAsPercent = settings.value.displayFrequenciesAsPercent)}, " +
                "actual ${formatFrequency(actual, boosted = actual > policy.selectableMaxFreq, policy = policy, displayAsPercent = settings.value.displayFrequenciesAsPercent)}"
        }
        val base = "Apply did not stick: $summary"
        return commandOutput?.takeIf { it.isNotBlank() }?.let { "$base | log: ${it.take(120)}" } ?: base
    }

    private fun formatExecutionMethod(methodId: String): String {
        return executionMethodLabel(methodId)
    }

    companion object {
        fun factory(
            repository: PerformanceRepository,
            settingsStorage: SettingsStorage,
            privilegedExecutionResolver: PrivilegedExecutionResolver,
            installedAppRepository: InstalledAppRepository,
            appAccessStore: AppAccessStore,
        ): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return TunerViewModel(
                        repository,
                        settingsStorage,
                        privilegedExecutionResolver,
                        installedAppRepository,
                        appAccessStore,
                    ) as T
                }
            }
        }
    }
}

private const val TAG = "ClusterTuneTuner"
