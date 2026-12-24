package dev.welles.weighttracker.day

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MonitorWeight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.weighttracker.data.Day
import dev.welles.weighttracker.data.Meal
import dev.welles.weighttracker.ui.AmountFields
import dev.welles.weighttracker.ui.AmountInput
import dev.welles.weighttracker.ui.AmountSaver
import dev.welles.weighttracker.ui.ConfirmDialog
import dev.welles.weighttracker.ui.Format
import dev.welles.weighttracker.ui.LoadContent
import dev.welles.weighttracker.ui.MealIcon
import dev.welles.weighttracker.ui.Messages
import dev.welles.weighttracker.ui.SectionCard
import dev.welles.weighttracker.ui.Smiley
import dev.welles.weighttracker.ui.TodayButton
import dev.welles.weighttracker.ui.WholeNumberField
import dev.welles.weighttracker.ui.barColor
import dev.welles.weighttracker.ui.calorieLevel
import dev.welles.weighttracker.ui.color
import dev.welles.weighttracker.ui.parseWhole
import dev.welles.weighttracker.update.UpdateBanner
import dev.welles.weighttracker.update.Updater
import java.time.LocalDate

/** Max. length of a dish's title (server Limits.TitleLength). */
private const val TITLE_LENGTH = 200

@Composable
fun DayScreen(vm: DayViewModel, updater: Updater, onEstimate: (LocalDate) -> Unit) {
    val date by vm.date.collectAsStateWithLifecycle()
    val load by vm.day.collectAsStateWithLifecycle()
    val meta by vm.meta.collectAsStateWithLifecycle()
    // The open dish's id (0 for a new one by hand, null for none) and its day: it opens on no other day.
    var openMeal by rememberSaveable { mutableStateOf<Int?>(null) }
    var openMealDate by rememberSaveable { mutableStateOf<String?>(null) }
    Messages(vm)
    LaunchedEffect(vm) { vm.mealDone.collect { openMeal = null } }
    SideEffect { vm.mealDialogOpen = openMeal != null }
    LaunchedEffect(vm) {
        vm.addMeal.collect {
            openMealDate = it.toString()
            openMeal = 0
        }
    }
    LifecycleResumeEffect(vm) {
        vm.refresh()
        onPauseOrDispose { vm.leave() }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        UpdateBanner(updater)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = vm::previous) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Vorheriger Tag") }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(vm.title(date), style = MaterialTheme.typography.titleLarge)
                Text(Format.long(date), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (date != LocalDate.now()) TodayButton(onClick = vm::today)
            IconButton(onClick = vm::next, enabled = date < LocalDate.now()) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Nächster Tag") }
        }
        LoadContent(load, onRetry = { vm.load() }) { day ->
            Summary(day, vm)
            if (day.meals.isEmpty()) {
                Text("Noch keine Gerichte an diesem Tag.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp))
            } else {
                SectionCard(padding = 0.dp) {
                    day.meals.forEachIndexed { i, meal ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        MealRow(meal) { openMealDate = day.date.toString(); openMeal = meal.id }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                if (meta?.ai == true) {
                    Button(onClick = { onEstimate(day.date) }) {
                        Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
                        Text("Gericht eintragen", Modifier.padding(start = 8.dp))
                    }
                    TextButton(onClick = { openMealDate = day.date.toString(); openMeal = 0 }) { Text("Von Hand") }
                } else {
                    Button(onClick = { openMealDate = day.date.toString(); openMeal = 0 }) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Text("Gericht eintragen", Modifier.padding(start = 8.dp))
                    }
                }
            }
            openMeal?.let { id ->
                val meal = day.meals.find { it.id == id }
                // Another day is shown by now, or the dish was deleted elsewhere meanwhile: closed for good, so that it
                // does not pop up later on its own.
                if (openMealDate == day.date.toString() && (id == 0 || meal != null)) {
                    // Keyed: each dish (and a new one) starts with its own fields, never those of the dialog before.
                    key(id) { MealDialog(meal, day.date, vm, onClose = { openMeal = null }) }
                } else {
                    LaunchedEffect(Unit) { openMeal = null }
                }
            }
        }
    }
}

@Composable
private fun Summary(day: Day, vm: DayViewModel) {
    val level = calorieLevel(day.totalCalories, day.goal)
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                Format.number(day.totalCalories),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (day.meals.isNotEmpty()) level.color else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                " / ${Format.number(day.goal)} kcal",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Smiley(day.averageScore, size = 36.dp)
        }
        Spacer(Modifier.size(8.dp))
        LinearProgressIndicator(
            progress = { if (day.goal <= 0) 1f else (day.totalCalories.toFloat() / day.goal).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
            color = level.barColor,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            drawStopIndicator = {},
        )
        Spacer(Modifier.size(8.dp))
        Text(
            Format.remaining(day.totalCalories, day.goal),
            style = MaterialTheme.typography.bodyMedium,
            color = if (day.exceeded) level.color else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(8.dp))
        DayWeight(day, vm)
    }
}

/** The day's weight with a quick entry; editing it again replaces the value or deletes it. */
@Composable
private fun DayWeight(day: Day, vm: DayViewModel) {
    var editing by rememberSaveable(day.date) { mutableStateOf(false) }
    var input by rememberSaveable(day.date) { mutableStateOf("") }
    var confirmDelete by rememberSaveable(day.date) { mutableStateOf(false) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    LaunchedEffect(vm, day.date) {
        vm.weightDone.collect { date ->
            if (date == day.date) {
                editing = false
                input = ""
            }
        }
    }
    val kg = day.weightKg
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.MonitorWeight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        if (kg != null && !editing) {
            Text("$kg kg", style = MaterialTheme.typography.bodyLarge)
            IconButton(onClick = { input = kg.toString(); editing = true }) { Icon(Icons.Outlined.Edit, "Gewicht ändern", Modifier.size(18.dp)) }
        } else {
            val save = { parseWhole(input)?.let { vm.saveWeight(it) } }
            WholeNumberField(input, { input = it }, "Gewicht", "kg", Modifier.weight(1f), onDone = { if (!busy) save() })
            TextButton(onClick = { save() }, enabled = !busy && parseWhole(input) != null) { Text("Eintragen") }
            // As in the web app: icons, the row is narrow.
            if (editing) {
                IconButton(onClick = { editing = false }) { Icon(Icons.Outlined.Close, "Abbrechen", Modifier.size(20.dp)) }
                if (kg != null) {
                    IconButton(onClick = { confirmDelete = true }, enabled = !busy) {
                        Icon(Icons.Outlined.Delete, "Gewicht löschen", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
    if (confirmDelete) {
        ConfirmDialog(
            "Gewicht löschen?", "Das Gewicht vom ${Format.day(day.date, LocalDate.now())} wird gelöscht.", "Löschen",
            onConfirm = vm::deleteWeight, onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun MealRow(meal: Meal, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MealIcon(meal.icon, meal.iconPending)
        Text(Format.label(meal.quantity, meal.unit, meal.title), Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("${Format.number(meal.calories)} kcal", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Smiley(meal.healthScore?.toDouble())
        if (meal.healthScore == null) Spacer(Modifier.width(24.dp))
    }
}

/** A dish: its AI rating with the reason, title, quantity and calories to correct, delete. Without [meal]: a new one by hand. */
@Composable
private fun MealDialog(meal: Meal?, date: LocalDate, vm: DayViewModel, onClose: () -> Unit) {
    var title by rememberSaveable { mutableStateOf(meal?.title ?: "") }
    var amount by rememberSaveable(stateSaver = AmountSaver) {
        mutableStateOf(meal?.let { AmountInput.of(it.quantity, it.unit, it.calories) } ?: AmountInput())
    }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (meal == null) "Gericht eintragen" else "Gericht") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (meal?.healthScore != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Smiley(meal.healthScore.toDouble(), size = 36.dp)
                        Text(meal.healthReason.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                OutlinedTextField(
                    title, { title = it.take(TITLE_LENGTH) }, label = { Text("Titel") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                AmountFields(amount) { amount = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (amount.valid) vm.saveMeal(meal, date, title, amount) },
                enabled = !busy && title.isNotBlank() && amount.valid,
            ) { Text("Speichern") }
        },
        dismissButton = {
            Row {
                if (meal != null) {
                    TextButton(onClick = { confirmDelete = true }, enabled = !busy) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
                }
                TextButton(onClick = onClose) { Text("Abbrechen") }
            }
        },
    )
    if (confirmDelete && meal != null) {
        ConfirmDialog("Gericht löschen?", "„${Format.label(meal.quantity, meal.unit, meal.title)}“ wird gelöscht.", "Löschen", onConfirm = { vm.deleteMeal(meal) }, onDismiss = { confirmDelete = false })
    }
}
