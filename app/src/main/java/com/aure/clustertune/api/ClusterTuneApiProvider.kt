package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi
import com.aure.clustertune.cli.CliLauncher
import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.Context
import android.content.ContentProviderResult
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * The provider declares no manifest permission: ClusterTune, root and the ADB shell are trusted, and
 * every other app is identified by its Binder UID and asked about once, like a root manager does.
 * The decision is remembered and can be changed in Settings.
 */
class ClusterTuneApiProvider : ContentProvider() {

    // Provider construction must stay cheap: no host, datastore, observer or coroutine until use.
    // Providers start with every ClusterTune process (also after boot and updates), so this is
    // where the command-line launcher is kept current, off the main thread.
    override fun onCreate(): Boolean {
        val appContext = requireNotNull(context).applicationContext
        Thread({ CliLauncher.publish(appContext) }, "clustertune-cli-launcher").start()
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = requireNotNull(context)
        val uid = Binder.getCallingUid()
        val packages = ctx.packageManager.getPackagesForUid(uid)?.toList().orEmpty()
        val identity = Binder.clearCallingIdentity()
        return try {
            runBlocking(Dispatchers.IO) {
                // Outside the request lock: waiting for the user must not hold up other callers.
                when (val access = authorize(ctx, uid, packages)) {
                    is AccessOutcome.Refused -> access.response
                    is AccessOutcome.Granted -> readExtras(extras)
                        ?.let { values -> ExternalApiRequests.execute(ctx, access.callerLabel, method, arg, values) }
                        ?: ExternalApiResponse(false, ClusterTuneApi.ErrorCode.INVALID_ARGUMENT, "Invalid extras")
                }
            }.toBundle()
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    override fun call(authority: String, method: String, arg: String?, extras: Bundle?): Bundle {
        require(authority == ClusterTuneApi.AUTHORITY) { "Unknown API authority" }
        return call(method, arg, extras)
    }

    private suspend fun authorize(context: Context, uid: Int, packages: List<String>): AccessOutcome {
        val store = ExternalApiRequests.container(context).appAccess
        return authorizeCaller(
            access = decideAccess(uid, Process.myUid(), packages, store.current()),
            callerLabelForTrusted = if (uid == ROOT_UID) "root" else "ClusterTune",
            labelFor = { packageName -> accessLabel(context, packageName) },
            showPrompt = { request -> AppAccessPrompt.show(context, request) },
            recordUse = store::recordUse,
            nowMillis = System.currentTimeMillis(),
        )
    }

    /** Unparcels caller extras as plain values; the service validates keys and types. Null if unreadable. */
    private fun readExtras(extras: Bundle?): Map<String, Any?>? = try {
        @Suppress("DEPRECATION")
        extras?.takeUnless { it.isEmpty }?.let { bundle -> bundle.keySet().associateWith { bundle.get(it) } }.orEmpty()
    } catch (_: RuntimeException) {
        null
    }

    /** Data paths expose nothing. Unapproved callers get a SecurityException; they are never prompted from here. */
    private fun unsupported(): Nothing {
        val ctx = requireNotNull(context)
        val uid = Binder.getCallingUid()
        val packages = ctx.packageManager.getPackagesForUid(uid)?.toList().orEmpty()
        val identity = Binder.clearCallingIdentity()
        val access = try {
            runBlocking(Dispatchers.IO) { decideAccess(uid, Process.myUid(), packages, ExternalApiRequests.container(ctx).appAccess.current()) }
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
        if (access != CallerAccess.Trusted && access !is CallerAccess.Allowed) {
            throw SecurityException("This app is not allowed to use ClusterTune's API")
        }
        throw UnsupportedOperationException("Use ContentResolver.call with a ClusterTune API method")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = unsupported()
    override fun getType(uri: Uri): String? = unsupported()
    override fun getTypeAnonymous(uri: Uri): String? = unsupported()
    override fun getStreamTypes(uri: Uri, mimeTypeFilter: String): Array<String>? = unsupported()
    override fun insert(uri: Uri, values: ContentValues?): Uri? = unsupported()
    override fun bulkInsert(uri: Uri, values: Array<out ContentValues>): Int = unsupported()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = unsupported()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = unsupported()
    override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> = unsupported()
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = unsupported()
    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? = unsupported()
    override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor? = unsupported()
    override fun canonicalize(url: Uri): Uri? = unsupported()
    override fun uncanonicalize(url: Uri): Uri? = unsupported()
    override fun refresh(uri: Uri, args: Bundle?, cancellationSignal: CancellationSignal?): Boolean = unsupported()
}

internal fun ExternalApiResponse.toBundle(): Bundle = Bundle().apply {
    putInt(ClusterTuneApi.Result.API_VERSION, ClusterTuneApi.VERSION)
    putBoolean(ClusterTuneApi.Result.OK, ok)
    putString(ClusterTuneApi.Result.CODE, code)
    message?.let { putString(ClusterTuneApi.Result.MESSAGE, it.take(1000)) }
    putString(ClusterTuneApi.Result.DATA, data.toString())
}
