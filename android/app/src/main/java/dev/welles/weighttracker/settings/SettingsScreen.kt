package dev.welles.weighttracker.settings

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.welles.weighttracker.AppContainer
import dev.welles.weighttracker.BuildConfig
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.Settings
import dev.welles.weighttracker.ui.BaseViewModel
import dev.welles.weighttracker.ui.ConfirmDialog
import dev.welles.weighttracker.ui.Load
import dev.welles.weighttracker.ui.LoadContent
import dev.welles.weighttracker.ui.Messages
import dev.welles.weighttracker.ui.SectionCard
import dev.welles.weighttracker.ui.WholeNumberField
import dev.welles.weighttracker.ui.parseWhole
import dev.welles.weighttracker.update.UpdateBanner
import dev.welles.weighttracker.update.UpdateState
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUi(
    val settings: Load<Settings> = Load.Loading,
    val goal: String = "",
    val target: String = "",
    val saving: Boolean = false,
    val checking: Boolean = false,
    /** The result of a manual update check. */
    val checkResult: String? = null,
)

class SettingsViewModel(private val container: AppContainer) : BaseViewModel() {
    private val api = container.api
    private val _ui = MutableStateFlow(SettingsUi())
    val ui: StateFlow<SettingsUi> = _ui.asStateFlow()
    val config = container.config
    val meta = container.meta
    val updater = container.updater

    /** The fields as last read from the server: a field that still shows them has not been edited since. */
    private var shownGoal = ""
    private var shownTarget = ""
    private var loadJob: Job? = null

    // The first load comes from the screen's resume (refresh).

    /** Back to the screen: the goals may have changed in the web app meanwhile. */
    fun refresh() = load(silent = true)

    /** [silent]: keep showing the goals while they are read again (an error only as a message while on screen). */
    fun load(silent: Boolean = false) {
        val loaded = _ui.value.settings is Load.Loaded
        if (!silent || !loaded) _ui.update { it.copy(settings = Load.Loading) }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                show(api.settings())
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (silent && loaded) backgroundMessage(e.message ?: "Fehler") else _ui.update { it.copy(settings = Load.Failed(e.message ?: "Fehler")) }
            }
            if (container.meta.value == null) container.refreshMeta()
        }
    }

    /** Takes the server's goals; a field the user is editing keeps what they typed. */
    private fun show(settings: Settings) {
        val goal = settings.dailyCalorieGoal.toString()
        val target = settings.targetWeightKg?.toString().orEmpty()
        _ui.update {
            it.copy(
                settings = Load.Loaded(settings),
                goal = if (it.goal == shownGoal) goal else it.goal,
                target = if (it.target == shownTarget) target else it.target,
            )
        }
        shownGoal = goal
        shownTarget = target
    }

    fun setGoal(text: String) = _ui.update { it.copy(goal = text) }
    fun setTarget(text: String) = _ui.update { it.copy(target = text) }

    fun save() {
        val s = _ui.value
        val goal = parseWhole(s.goal) ?: return message("Bitte ein Tageskalorienziel eingeben.")
        val target = if (s.target.isBlank()) null else parseWhole(s.target) ?: return
        // A refresh still under way would put the old goals back after the save.
        loadJob?.cancel()
        write({ busy -> _ui.update { it.copy(saving = busy) } }, {
            show(api.saveSettings(Settings(goal, target)))
            message("Gespeichert")
        })
    }

    fun checkForUpdate() {
        viewModelScope.launch {
            _ui.update { it.copy(checking = true, checkResult = null) }
            val error = updater.check()
            container.refreshMeta()
            val result = when {
                error != null -> error
                updater.state.value is UpdateState.Idle -> "Die App ist aktuell."
                else -> null
            }
            _ui.update { it.copy(checking = false, checkResult = result) }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            try {
                container.disconnect()
            } catch (e: IOException) {
                Log.w("Settings", "Disconnect failed", e)
                message("Die Verbindung konnte nicht getrennt werden.")
            }
        }
    }
}

/** Goals, the connection and the app's version with its update. */
@Composable
fun SettingsScreen(vm: SettingsViewModel, onResetup: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val config by vm.config.collectAsStateWithLifecycle()
    val meta by vm.meta.collectAsStateWithLifecycle()
    var confirmDisconnect by rememberSaveable { mutableStateOf(false) }
    Messages(vm)
    LifecycleResumeEffect(vm) {
        vm.refresh()
        onPauseOrDispose {}
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Einstellungen", style = MaterialTheme.typography.titleLarge)
        SectionCard {
            Text("Ziele", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
            LoadContent(ui.settings, onRetry = { vm.load() }) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    WholeNumberField(ui.goal, vm::setGoal, "Tageskalorienziel", "kcal", Modifier.fillMaxWidth())
                    WholeNumberField(ui.target, vm::setTarget, "Zielgewicht (optional)", "kg", Modifier.fillMaxWidth(), onDone = vm::save)
                    Button(onClick = vm::save, enabled = !ui.saving) { Text("Speichern") }
                }
            }
        }

        // HOOK(notifications): a "Benachrichtigungen" card goes here: the morning weight reminder (on/off, time) with
        // direct entry from the notification, and the persistent "today's calories vs goal" notification (on/off).

        SectionCard {
            Text("Verbindung", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.Cloud, null, tint = MaterialTheme.colorScheme.primary)
                Column {
                    Text(config?.host.orEmpty())
                    meta?.let {
                        Text("Server ${it.version}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onResetup) { Text("Neu einrichten") }
                TextButton(onClick = { confirmDisconnect = true }) { Text("Trennen", color = MaterialTheme.colorScheme.error) }
            }
        }

        SectionCard {
            Text("App", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
            Text("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodyMedium)
            if (vm.updater.enabled) {
                UpdateBanner(vm.updater, Modifier.padding(vertical = 8.dp), dismissible = false)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(onClick = vm::checkForUpdate, enabled = !ui.checking) { Text("Nach Updates suchen") }
                    if (ui.checking) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
                ui.checkResult?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                Text(
                    "Debug-Build: aktualisiert sich nicht selbst.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (confirmDisconnect) {
        ConfirmDialog(
            "Verbindung trennen?", "Die Zugangsdaten werden von diesem Gerät gelöscht. Zum erneuten Verbinden braucht es den QR-Code aus der Web-App.",
            "Trennen", onConfirm = vm::disconnect, onDismiss = { confirmDisconnect = false },
        )
    }
}
