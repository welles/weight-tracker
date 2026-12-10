package dev.welles.weighttracker.settings

import android.util.Log
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.IconButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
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
import dev.welles.weighttracker.notify.NotificationPrefs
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
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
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
    private val notifications = container.notifications

    /** Null until read, so that the switches do not flicker from off to on. */
    val notificationPrefs: StateFlow<NotificationPrefs?> =
        notifications.prefs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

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

    fun notificationsPermitted() = notifications.permitted()

    // In the app's scope: the alarm is set even when the screen is left at once.
    fun setReminder(enabled: Boolean) {
        container.scope.launch { notifications.setReminder(enabled) }
    }

    fun setReminderTime(time: LocalTime) {
        container.scope.launch { notifications.setReminderTime(time) }
    }

    fun setCalories(enabled: Boolean) {
        container.scope.launch { notifications.setCalories(enabled) }
    }

    fun setMeals(enabled: Boolean) {
        container.scope.launch { notifications.setMeals(enabled) }
    }

    /** Puts [time] in place of the meal time at [index], or adds it with a null [index]. */
    fun setMealTime(index: Int?, time: LocalTime) {
        val times = notificationPrefs.value?.mealTimes ?: return
        val changed = if (index == null || index !in times.indices) times + time else times.toMutableList().also { it[index] = time }
        container.scope.launch { notifications.setMealTimes(changed) }
    }

    fun removeMealTime(index: Int) {
        val times = notificationPrefs.value?.mealTimes ?: return
        if (index !in times.indices) return
        container.scope.launch { notifications.setMealTimes(times.filterIndexed { i, _ -> i != index }) }
    }

    fun notificationsDenied() =
        message("Ohne die Erlaubnis für Benachrichtigungen geht das nicht. Sie lässt sich in den Android-Einstellungen der App erteilen.")
}

private enum class NotificationFeature { Reminder, Meals, Calories }

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")

/** Which time the picker is open for: the morning reminder, a new meal time, or the meal time at that index (≥ 0). */
private const val PICK_REMINDER = -1
private const val PICK_NEW_MEAL = -2

/** The morning reminder, the meal reminders and the persistent calories; switching one on asks for the permission to notify. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NotificationsCard(vm: SettingsViewModel) {
    val prefs by vm.notificationPrefs.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf<NotificationFeature?>(null) }
    var pickTime by rememberSaveable { mutableStateOf<Int?>(null) }

    fun turnOn(feature: NotificationFeature) = when (feature) {
        NotificationFeature.Reminder -> vm.setReminder(true)
        NotificationFeature.Meals -> vm.setMeals(true)
        NotificationFeature.Calories -> vm.setCalories(true)
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val feature = asking
        when {
            !granted -> vm.notificationsDenied()
            feature != null -> turnOn(feature)
        }
        asking = null
    }

    fun enable(feature: NotificationFeature) {
        if (vm.notificationsPermitted()) {
            turnOn(feature)
        } else {
            asking = feature
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    SectionCard {
        Text("Benachrichtigungen", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
        val p = prefs ?: return@SectionCard
        SwitchRow(
            "Morgendliche Erinnerung",
            "Erinnert ans Wiegen, wenn für heute noch kein Gewicht eingetragen ist. Das Gewicht lässt sich direkt in der Benachrichtigung eintragen.",
            p.reminder,
        ) { if (it) enable(NotificationFeature.Reminder) else vm.setReminder(false) }
        if (p.reminder) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Uhrzeit", Modifier.weight(1f))
                TextButton(onClick = { pickTime = PICK_REMINDER }) { Text(p.reminderTime.format(timeFormat)) }
            }
        }
        SwitchRow(
            "Erinnerung an Gerichte",
            "Erinnert zu jeder der Uhrzeiten daran, die Gerichte einzutragen. Ein Tippen darauf öffnet das Eintragen.",
            p.meals,
            Modifier.padding(top = 12.dp),
        ) { if (it) enable(NotificationFeature.Meals) else vm.setMeals(false) }
        if (p.meals) {
            if (p.mealTimes.isEmpty()) {
                Text(
                    "Keine Uhrzeiten: Es kommt keine Erinnerung.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            p.mealTimes.forEachIndexed { i, time ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { pickTime = i }) { Text(time.format(timeFormat)) }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { vm.removeMealTime(i) }) { Icon(Icons.Outlined.Delete, "${time.format(timeFormat)} entfernen") }
                }
            }
            TextButton(onClick = { pickTime = PICK_NEW_MEAL }) {
                Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                Text("Uhrzeit hinzufügen", Modifier.padding(start = 8.dp))
            }
        }
        SwitchRow(
            "Kalorien heute",
            "Zeigt dauerhaft die Kalorien des Tages und was noch zum Ziel bleibt.",
            p.calories,
            Modifier.padding(top = 12.dp),
        ) { if (it) enable(NotificationFeature.Calories) else vm.setCalories(false) }

        pickTime?.let { target ->
            val initial = when (target) {
                PICK_REMINDER -> p.reminderTime
                PICK_NEW_MEAL -> LocalTime.of(12, 0)
                else -> p.mealTimes.getOrNull(target)
            }
            // The meal time was removed meanwhile.
            if (initial == null) {
                LaunchedEffect(Unit) { pickTime = null }
                return@let
            }
            val state = rememberTimePickerState(initial.hour, initial.minute, is24Hour = true)
            AlertDialog(
                onDismissRequest = { pickTime = null },
                title = { Text(if (target == PICK_REMINDER) "Uhrzeit der Erinnerung" else "Erinnerung an Gerichte") },
                text = { TimePicker(state) },
                confirmButton = {
                    TextButton(onClick = {
                        val time = LocalTime.of(state.hour, state.minute)
                        when (target) {
                            PICK_REMINDER -> vm.setReminderTime(time)
                            PICK_NEW_MEAL -> vm.setMealTime(null, time)
                            else -> vm.setMealTime(target, time)
                        }
                        pickTime = null
                    }) { Text("OK") }
                },
                dismissButton = { TextButton(onClick = { pickTime = null }) { Text("Abbrechen") } },
            )
        }
    }
}

@Composable
private fun SwitchRow(title: String, text: String, checked: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onChange)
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

        NotificationsCard(vm)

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
