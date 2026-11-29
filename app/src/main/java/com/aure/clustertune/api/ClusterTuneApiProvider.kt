package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi
import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentValues
import android.content.pm.PackageManager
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
 * The provider has no static manifest permission because adb's shell UID must also reach it.
 * Every entry point enforces the same runtime permission/UID check before using any app data.
 */
class ClusterTuneApiProvider : ContentProvider() {

    // Provider construction must stay cheap: no host, datastore, observer or coroutine until use.
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        enforceCaller()
        val callerUid = Binder.getCallingUid()
        val callerLabel = when (callerUid) {
            0 -> "root"
            2000 -> "adb shell"
            else -> context!!.packageManager.getPackagesForUid(callerUid)?.sorted()?.joinToString().orEmpty()
                .ifEmpty { "UID $callerUid" }.take(240)
        }
        val identity = Binder.clearCallingIdentity()
        return try {
            val response = readExtras(extras)?.let { values ->
                runBlocking(Dispatchers.IO) {
                    ExternalApiRequests.execute(requireNotNull(context), callerLabel, method, arg, values)
                }
            } ?: ExternalApiResponse(false, "invalid_argument", "Invalid extras")
            response.toBundle()
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    override fun call(authority: String, method: String, arg: String?, extras: Bundle?): Bundle {
        enforceCaller()
        require(authority == ClusterTuneApi.AUTHORITY) { "Unknown API authority" }
        return call(method, arg, extras)
    }

    /** Unparcels caller extras as plain values; the service validates keys and types. Null if unreadable. */
    private fun readExtras(extras: Bundle?): Map<String, Any?>? = try {
        @Suppress("DEPRECATION")
        extras?.takeUnless { it.isEmpty }?.let { bundle -> bundle.keySet().associateWith { bundle.get(it) } }.orEmpty()
    } catch (_: RuntimeException) {
        null
    }

    private fun enforceCaller() {
        val ctx = requireNotNull(context)
        val uid = Binder.getCallingUid()
        val granted = ctx.checkPermission(ClusterTuneApi.PERMISSION_CONTROL_PROFILES, Binder.getCallingPid(), uid) == PackageManager.PERMISSION_GRANTED
        if (!isExternalApiCallerAllowed(uid, Process.myUid(), granted)) {
            throw SecurityException("ClusterTune API requires an explicit grant of ${ClusterTuneApi.PERMISSION_CONTROL_PROFILES}")
        }
    }

    private fun unsupported(): Nothing {
        enforceCaller()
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
