package com.aure.clustertune.api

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
import com.aure.clustertune.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The provider has no static manifest permission because adb's shell UID must also reach it.
 * Every entry point enforces the same runtime permission/UID check before using any app data.
 */
class ClusterTuneApiProvider : ContentProvider() {
    private val container by lazy { AppContainer(requireNotNull(context)) }
    private val requests = Mutex()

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
            val validationFailure = validateExtras(extras)
            val response = validationFailure ?: runBlocking(Dispatchers.IO) {
                requests.withLock {
                    ExternalApiService(PerformanceExternalApiBackend(container, callerLabel)).execute(method, arg)
                }
            }
            response.toBundle()
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    override fun call(authority: String, method: String, arg: String?, extras: Bundle?): Bundle {
        enforceCaller()
        require(authority == ClusterTuneApiContract.AUTHORITY) { "Unknown API authority" }
        return call(method, arg, extras)
    }

    private fun validateExtras(extras: Bundle?): ExternalApiResponse? {
        return try {
            if (extras == null || extras.isEmpty) return null
            if (extras.keySet() != setOf(ClusterTuneApiContract.EXTRA_API_VERSION)) {
                return ExternalApiResponse(false, "invalid_argument", "Only the api_version extra is supported")
            }
            @Suppress("DEPRECATION")
            val version = extras.get(ClusterTuneApiContract.EXTRA_API_VERSION)
            if (version !is Int || version != ClusterTuneApiContract.VERSION) {
                ExternalApiResponse(false, "unsupported_version", "Supported API version: ${ClusterTuneApiContract.VERSION}")
            } else null
        } catch (_: RuntimeException) {
            ExternalApiResponse(false, "invalid_argument", "Invalid extras")
        }
    }

    private fun enforceCaller() {
        val ctx = requireNotNull(context)
        val uid = Binder.getCallingUid()
        val granted = ctx.checkPermission(ClusterTuneApiContract.CONTROL_PERMISSION, Binder.getCallingPid(), uid) == PackageManager.PERMISSION_GRANTED
        if (!isExternalApiCallerAllowed(uid, Process.myUid(), granted)) {
            throw SecurityException("ClusterTune API requires an explicit grant of ${ClusterTuneApiContract.CONTROL_PERMISSION}")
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
    putInt(ClusterTuneApiContract.EXTRA_API_VERSION, ClusterTuneApiContract.VERSION)
    putBoolean(ClusterTuneApiContract.RESULT_OK, ok)
    putString(ClusterTuneApiContract.RESULT_CODE, code)
    message?.let { putString(ClusterTuneApiContract.RESULT_MESSAGE, it.take(1000)) }
    putString(ClusterTuneApiContract.RESULT_DATA, data.toString())
}
