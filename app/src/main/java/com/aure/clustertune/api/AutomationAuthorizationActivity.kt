package com.aure.clustertune.api

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.aure.clustertune.AppContainer
import com.aure.clustertune.R
import com.aure.clustertune.api.contract.ClusterTuneApi.Automation
import com.aure.clustertune.model.AppSettings
import com.aure.clustertune.model.HistoryEventType
import com.aure.clustertune.ui.AppIcon
import com.aure.clustertune.ui.theme.ClusterTuneTheme
import kotlinx.coroutines.launch

/** Surfaces a registration request: a dialog over the current app, plus a notification Android cannot block. */
internal object AutomationAuthorizationPrompt {
    private const val CHANNEL_ID = "automation_access_requests"

    fun show(context: Context, request: AutomationAuthorizationRequest) {
        notify(context, request)
        // Android can block activity starts from the background; the notification then carries the request.
        runCatching { context.startActivity(AutomationAuthorizationActivity.intent(context, request.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.i("ClusterTuneAutomation", "Authorization dialog could not be opened directly", it) }
    }

    fun cancel(context: Context, requestId: String) {
        NotificationManagerCompat.from(context).cancel(notificationId(requestId))
    }

    private fun notify(context: Context, request: AutomationAuthorizationRequest) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.automation_channel_name), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = context.getString(R.string.automation_channel_description) },
        )
        val open = PendingIntent.getActivity(
            context, notificationId(request.id), AutomationAuthorizationActivity.intent(context, request.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_underclock)
            .setContentTitle(context.getString(R.string.automation_notification_title, request.label))
            .setContentText(context.getString(R.string.automation_notification_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(AutomationAuthorizationRequests.TIMEOUT_MILLIS)
            .build()
        NotificationManagerCompat.from(context).notify(notificationId(request.id), notification)
    }

    private fun notificationId(requestId: String) = 4200 + (requestId.hashCode() and 0xfff)
}

/** Asks the user to approve one pending automation registration, then shows the token once. */
class AutomationAuthorizationActivity : ComponentActivity() {
    private val requestId = mutableStateOf<String?>(null)
    private val grantedToken = mutableStateOf<String?>(null)
    private val container by lazy { AppContainer(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestId.value = intent.getStringExtra(EXTRA_REQUEST_ID)
        val settingsFlow = container.settingsStorage.settings
        setContent {
            val settings by settingsFlow.collectAsState(initial = AppSettings())
            ClusterTuneTheme(settings = settings) {
                Content()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        grantedToken.value = null
        requestId.value = intent.getStringExtra(EXTRA_REQUEST_ID)
    }

    @Composable
    private fun Content() {
        val token = grantedToken.value
        val id = requestId.value
        val request = remember(id, token) { id?.let { AutomationAuthorizationRequests.get(it, System.currentTimeMillis()) } }
        val granted = remember(id) { mutableStateOf<AutomationAuthorizationRequest?>(null) }
        when {
            token != null && granted.value != null -> GrantedDialog(granted.value!!, token)
            request == null -> ExpiredDialog()
            else -> RequestDialog(request, onAllow = { granted.value = request; allow(request) }, onDeny = { deny(request) })
        }
    }

    @Composable
    private fun RequestDialog(request: AutomationAuthorizationRequest, onAllow: () -> Unit, onDeny: () -> Unit) {
        val icon = remember(request.packageName) { loadIcon(request.packageName) }
        AlertDialog(
            onDismissRequest = onDeny,
            properties = DialogProperties(dismissOnClickOutside = false),
            icon = { AppIcon(icon = icon, contentDescription = null, modifier = Modifier.size(48.dp)) },
            title = { Text(stringResource(R.string.automation_request_title, request.label)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.automation_request_message, request.label))
                    Text(request.packageName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = onAllow) { Text(stringResource(R.string.automation_allow)) } },
            dismissButton = { TextButton(onClick = onDeny) { Text(stringResource(R.string.automation_deny)) } },
        )
    }

    @Composable
    private fun GrantedDialog(request: AutomationAuthorizationRequest, token: String) {
        AlertDialog(
            onDismissRequest = ::finish,
            title = { Text(stringResource(R.string.automation_granted_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.automation_granted_message, request.label))
                    SelectionContainer {
                        Text(token, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = { TextButton(onClick = ::finish) { Text(stringResource(R.string.automation_done)) } },
            dismissButton = { TextButton(onClick = { copy(token) }) { Text(stringResource(R.string.automation_copy_token)) } },
        )
    }

    @Composable
    private fun ExpiredDialog() {
        AlertDialog(
            onDismissRequest = ::finish,
            text = { Text(stringResource(R.string.automation_request_expired)) },
            confirmButton = { TextButton(onClick = ::finish) { Text(stringResource(R.string.automation_done)) } },
        )
    }

    private fun allow(request: AutomationAuthorizationRequest) {
        lifecycleScope.launch {
            // Removing first makes a second tap (or a second dialog for the same request) a no-op.
            if (AutomationAuthorizationRequests.remove(request.id) == null) return@launch finish()
            AutomationAuthorizationPrompt.cancel(this@AutomationAuthorizationActivity, request.id)
            val token = AutomationClientStore(this@AutomationAuthorizationActivity).register(request.packageName, request.label)
            sendBroadcast(Intent(Automation.ACTION_REGISTERED).setPackage(request.packageName).putExtra(Automation.EXTRA_TOKEN, token))
            container.historyLogger.record(HistoryEventType.SERVICE, "Automation access granted", "${request.label} (${request.packageName})")
            grantedToken.value = token
        }
    }

    private fun deny(request: AutomationAuthorizationRequest) {
        if (AutomationAuthorizationRequests.remove(request.id) != null) {
            AutomationAuthorizationPrompt.cancel(this, request.id)
            sendBroadcast(Intent(Automation.ACTION_REGISTRATION_DENIED).setPackage(request.packageName))
        }
        finish()
    }

    private fun copy(token: String) {
        val clip = ClipData.newPlainText("ClusterTune automation token", token).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, R.string.automation_token_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadIcon(packageName: String): Drawable? = container.installedAppRepository.loadIcon(packageName)

    override fun onDestroy() {
        container.close()
        super.onDestroy()
    }

    internal companion object {
        private const val EXTRA_REQUEST_ID = "request_id"

        fun intent(context: Context, requestId: String): Intent =
            Intent(context, AutomationAuthorizationActivity::class.java).putExtra(EXTRA_REQUEST_ID, requestId)
    }
}
