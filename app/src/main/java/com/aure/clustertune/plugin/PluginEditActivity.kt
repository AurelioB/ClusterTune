package com.aure.clustertune.plugin

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.aure.clustertune.AppContainer
import com.aure.clustertune.R
import com.aure.clustertune.api.AccessDecision
import com.aure.clustertune.api.AccessRequestDialog
import com.aure.clustertune.api.AppAccessPrompt
import com.aure.clustertune.api.appLabel
import com.aure.clustertune.api.contract.ClusterTuneApi.Method
import com.aure.clustertune.model.AppSettings
import com.aure.clustertune.model.PerformanceProfile
import com.aure.clustertune.ui.theme.ClusterTuneTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Configuration screen opened by an automation app ("Plugin → ClusterTune"). Hosts open it for a
 * result, so Android reports which app is asking: the first time, the user is asked to allow it.
 */
class PluginEditActivity : ComponentActivity() {
    private sealed interface Phase {
        data object Loading : Phase
        data object NoHost : Phase
        data class NeedsApproval(val host: String, val label: String) : Phase
        data class Denied(val label: String) : Phase
        data class Configure(val host: String, val label: String, val profiles: List<PerformanceProfile>) : Phase
    }

    private val container by lazy { AppContainer(this) }
    private var phase by mutableStateOf<Phase>(Phase.Loading)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settingsFlow = container.settingsStorage.settings
        val existing = intent.getBundleExtra(LocalePlugin.EXTRA_BUNDLE)?.let { bundle ->
            @Suppress("DEPRECATION")
            runCatching { bundle.keySet().associateWith { bundle.get(it) } }.getOrNull()
        }?.let(PluginAction::from)
        setContent {
            val settings by settingsFlow.collectAsState(initial = AppSettings())
            ClusterTuneTheme(settings = settings) {
                Surface(Modifier.fillMaxSize()) { Content(existing) }
            }
        }
        load()
    }

    private fun load() {
        val host = callingPackage?.takeIf { it != packageName }
        if (host == null) {
            phase = Phase.NoHost
            return
        }
        lifecycleScope.launch {
            val label = appLabel(this@PluginEditActivity, host) ?: host
            val entry = container.appAccess.current().firstOrNull { it.packageName == host }
            phase = when (entry?.decision) {
                AccessDecision.ALLOWED -> configure(host, entry.label)
                AccessDecision.DENIED -> Phase.Denied(entry.label)
                null -> Phase.NeedsApproval(host, label)
            }
        }
    }

    private suspend fun configure(host: String, label: String): Phase.Configure =
        Phase.Configure(host, label, runCatching { container.repository.observeState().first().displayProfiles }.getOrDefault(emptyList()))

    @Composable
    private fun Content(existing: PluginAction?) {
        when (val current = phase) {
            Phase.Loading -> Unit
            Phase.NoHost -> Message(stringResource(R.string.plugin_no_host))
            is Phase.Denied -> Message(stringResource(R.string.plugin_host_denied, current.label))
            is Phase.NeedsApproval -> AccessRequestDialog(
                label = current.label,
                packageName = current.host,
                icon = remember(current.host) { container.installedAppRepository.loadIcon(current.host) },
                onAllow = { decide(current, AccessDecision.ALLOWED) },
                onDeny = { decide(current, AccessDecision.DENIED) },
            )
            is Phase.Configure -> Editor(current, existing)
        }
    }

    private fun decide(request: Phase.NeedsApproval, decision: AccessDecision) {
        lifecycleScope.launch {
            AppAccessPrompt.record(container, request.host, request.label, decision)
            if (decision == AccessDecision.ALLOWED) {
                phase = configure(request.host, request.label)
            } else {
                setResult(Activity.RESULT_CANCELED)
                finish()
            }
        }
    }

    @Composable
    private fun Message(text: String) {
        AlertDialog(
            onDismissRequest = ::cancel,
            text = { Text(text) },
            confirmButton = { TextButton(onClick = ::cancel) { Text(stringResource(R.string.access_close)) } },
        )
    }

    @Composable
    private fun Editor(config: Phase.Configure, existing: PluginAction?) {
        var method by remember { mutableStateOf(existing?.method ?: Method.APPLY_PROFILE) }
        var arg by remember { mutableStateOf(existing?.arg.orEmpty()) }
        val needsArg = PluginAction.needsArgument(method)
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.plugin_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.plugin_subtitle, config.label), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            PluginAction.METHODS.forEach { option ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { if (method != option) { method = option; arg = "" } },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = method == option, onClick = null)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(methodLabel(option), style = MaterialTheme.typography.titleSmall)
                        Text(methodDescription(option), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (method == Method.APPLY_PROFILE && config.profiles.isNotEmpty()) {
                Text(stringResource(R.string.plugin_pick_profile), style = MaterialTheme.typography.titleSmall)
                config.profiles.forEach { profile ->
                    FilterChip(selected = arg == profile.id, onClick = { arg = profile.id }, label = { Text(profile.name) })
                }
            }
            if (needsArg) {
                OutlinedTextField(
                    value = arg,
                    onValueChange = { arg = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(argLabel(method)) },
                    placeholder = { Text(argExample(method), fontFamily = FontFamily.Monospace) },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    minLines = if (method == Method.SET_VALUES || method == Method.SET_APP_ASSIGNMENT) 3 else 1,
                )
                Text(stringResource(R.string.plugin_variables_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(stringResource(R.string.plugin_results_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = ::cancel) { Text(stringResource(R.string.plugin_cancel)) }
                Button(onClick = { save(config, method, arg.trim()) }, enabled = !needsArg || arg.isNotBlank()) {
                    Text(stringResource(R.string.plugin_save))
                }
            }
        }
    }

    private fun save(config: Phase.Configure, method: String, arg: String) {
        lifecycleScope.launch {
            val key = container.appAccess.pluginKey(config.host) ?: return@launch cancel()
            val action = PluginAction(method, arg.takeIf { PluginAction.needsArgument(method) }, config.host, key)
            val bundle = Bundle().apply { action.toBundleValues().forEach(::putString) }
            val blurb = blurb(action, config.profiles)
            setResult(Activity.RESULT_OK, Intent()
                .putExtra(LocalePlugin.EXTRA_BUNDLE, bundle)
                .putExtra(LocalePlugin.EXTRA_BLURB, blurb)
                .putExtra(TaskerExtensions.REQUESTED_TIMEOUT, TaskerExtensions.TIMEOUT_MILLIS)
                .putExtra(TaskerExtensions.RELEVANT_VARIABLES, PluginVariables.RELEVANT))
            finish()
        }
    }

    private fun cancel() {
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    private fun blurb(action: PluginAction, profiles: List<PerformanceProfile>): String {
        val target = when (action.method) {
            Method.APPLY_PROFILE -> profiles.firstOrNull { it.id == action.arg }?.name ?: action.arg
            else -> action.arg
        }
        return listOfNotNull(methodLabel(action.method), target?.take(80)).joinToString(": ")
    }

    private fun methodLabel(method: String) = getString(when (method) {
        Method.APPLY_PROFILE -> R.string.plugin_method_apply_profile
        Method.SET_VALUES -> R.string.plugin_method_set_values
        Method.SET_APP_ASSIGNMENT -> R.string.plugin_method_set_assignment
        Method.CLEAR_APP_ASSIGNMENT -> R.string.plugin_method_clear_assignment
        else -> R.string.plugin_method_get_current
    })

    private fun methodDescription(method: String) = getString(when (method) {
        Method.APPLY_PROFILE -> R.string.plugin_method_apply_profile_description
        Method.SET_VALUES -> R.string.plugin_method_set_values_description
        Method.SET_APP_ASSIGNMENT -> R.string.plugin_method_set_assignment_description
        Method.CLEAR_APP_ASSIGNMENT -> R.string.plugin_method_clear_assignment_description
        else -> R.string.plugin_method_get_current_description
    })

    private fun argLabel(method: String) = getString(when (method) {
        Method.APPLY_PROFILE -> R.string.plugin_arg_profile
        Method.CLEAR_APP_ASSIGNMENT -> R.string.plugin_arg_package
        Method.SET_APP_ASSIGNMENT -> R.string.plugin_arg_assignment
        else -> R.string.plugin_arg_settings
    })

    private fun argExample(method: String) = when (method) {
        Method.APPLY_PROFILE -> "stock"
        Method.SET_VALUES -> "cpu0.max=1500 gpu.max=600"
        Method.SET_APP_ASSIGNMENT -> "com.example.game stock"
        else -> "com.example.game"
    }

    override fun onDestroy() {
        container.close()
        super.onDestroy()
    }
}
