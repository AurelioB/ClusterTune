package com.aure.clustertune.api

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.aure.clustertune.AppContainer
import com.aure.clustertune.R
import com.aure.clustertune.model.AppSettings
import com.aure.clustertune.model.HistoryEventType
import com.aure.clustertune.ui.AppIcon
import com.aure.clustertune.ui.theme.ClusterTuneTheme
import kotlinx.coroutines.launch

/** The access question, shared by the request dialog and the plugin configuration screen. */
@Composable
internal fun AccessRequestDialog(label: String, packageName: String, icon: Drawable?, onAllow: () -> Unit, onDeny: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDeny,
        properties = DialogProperties(dismissOnClickOutside = false),
        icon = { AppIcon(icon = icon, contentDescription = null, modifier = Modifier.size(48.dp)) },
        title = { Text(stringResource(R.string.access_request_title, label)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (packageName == ADB_PACKAGE) {
                    Text(stringResource(R.string.access_request_message_adb))
                } else {
                    Text(stringResource(R.string.access_request_message, label))
                    Text(packageName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { TextButton(onClick = onAllow) { Text(stringResource(R.string.access_allow)) } },
        dismissButton = { TextButton(onClick = onDeny) { Text(stringResource(R.string.access_deny)) } },
    )
}

internal object AppAccessPrompt {
    private const val CHANNEL_ID = "app_access_requests"

    /** Shows the question over the current app, plus a notification in case Android blocks a background activity start. */
    fun show(context: Context, request: AppAccessRequest) {
        notify(context, request)
        runCatching { context.startActivity(AppAccessRequestActivity.intent(context, request.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.i("ClusterTuneAccess", "Access dialog could not be opened directly", it) }
    }

    /** Stores the answer, ends any pending request for the app and records it in History. */
    suspend fun record(container: AppContainer, packageName: String, label: String, decision: AccessDecision, requestId: String? = null) {
        container.appAccess.decide(packageName, label, decision)
        requestId?.let { id ->
            AppAccessRequests.finish(id, decision)
            NotificationManagerCompat.from(container.appContext).cancel(notificationId(id))
        }
        val title = if (decision == AccessDecision.ALLOWED) "App access allowed" else "App access denied"
        container.historyLogger.record(HistoryEventType.SERVICE, title, "$label ($packageName)")
    }

    private fun notify(context: Context, request: AppAccessRequest) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.access_channel_name), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = context.getString(R.string.access_channel_description) },
        )
        val open = PendingIntent.getActivity(
            context, notificationId(request.id), AppAccessRequestActivity.intent(context, request.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_underclock)
            .setContentTitle(context.getString(R.string.access_notification_title, request.label))
            .setContentText(context.getString(R.string.access_notification_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(AppAccessRequests.TIMEOUT_MILLIS)
            .build()
        NotificationManagerCompat.from(context).notify(notificationId(request.id), notification)
    }

    private fun notificationId(requestId: String) = 4200 + (requestId.hashCode() and 0xfff)
}

/** Asks the user whether a calling app may control ClusterTune. */
class AppAccessRequestActivity : ComponentActivity() {
    private val requestId = mutableStateOf<String?>(null)
    private val container by lazy { AppContainer(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestId.value = intent.getStringExtra(EXTRA_REQUEST_ID)
        val settingsFlow = container.settingsStorage.settings
        setContent {
            val settings by settingsFlow.collectAsState(initial = AppSettings())
            ClusterTuneTheme(settings = settings) { Content() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestId.value = intent.getStringExtra(EXTRA_REQUEST_ID)
    }

    @Composable
    private fun Content() {
        val id = requestId.value
        val request = remember(id) { id?.let { AppAccessRequests.get(it, System.currentTimeMillis()) } }
        if (request == null) {
            AlertDialog(
                onDismissRequest = ::finish,
                text = { Text(stringResource(R.string.access_request_expired)) },
                confirmButton = { TextButton(onClick = ::finish) { Text(stringResource(R.string.access_close)) } },
            )
            return
        }
        val icon = remember(request.packageName) { container.installedAppRepository.loadIcon(request.packageName) }
        AccessRequestDialog(
            label = request.label,
            packageName = request.packageName,
            icon = icon,
            onAllow = { decide(request, AccessDecision.ALLOWED) },
            onDeny = { decide(request, AccessDecision.DENIED) },
        )
    }

    private fun decide(request: AppAccessRequest, decision: AccessDecision) {
        lifecycleScope.launch {
            // A request can also expire or be answered from another dialog; then only close.
            if (AppAccessRequests.get(request.id, System.currentTimeMillis()) != null) {
                AppAccessPrompt.record(container, request.packageName, request.label, decision, request.id)
            }
            finish()
        }
    }

    override fun onDestroy() {
        container.close()
        super.onDestroy()
    }

    internal companion object {
        private const val EXTRA_REQUEST_ID = "request_id"

        fun intent(context: Context, requestId: String): Intent =
            Intent(context, AppAccessRequestActivity::class.java).putExtra(EXTRA_REQUEST_ID, requestId)
    }
}
