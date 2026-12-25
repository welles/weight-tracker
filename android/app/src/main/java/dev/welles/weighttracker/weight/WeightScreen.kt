package dev.welles.weighttracker.weight

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.weighttracker.data.WeightStats
import dev.welles.weighttracker.ui.ConfirmDialog
import dev.welles.weighttracker.ui.Format
import dev.welles.weighttracker.ui.LoadContent
import dev.welles.weighttracker.ui.Messages
import dev.welles.weighttracker.ui.SectionCard
import dev.welles.weighttracker.ui.TodayButton
import dev.welles.weighttracker.ui.Trend
import dev.welles.weighttracker.ui.WholeNumberField
import dev.welles.weighttracker.ui.bad
import dev.welles.weighttracker.ui.changeTrend
import dev.welles.weighttracker.ui.good
import dev.welles.weighttracker.ui.parseWhole
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.launch

private val ranges = listOf(30 to "30 Tage", 90 to "90 Tage", 365 to "1 Jahr", 0 to "Alles")

/** Rows of the list before "Alle … anzeigen". */
private const val LIST_ROWS = 60

@Composable
fun WeightScreen(vm: WeightViewModel, onOpenSettings: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    Messages(vm)
    LifecycleResumeEffect(vm) {
        vm.refresh()
        onPauseOrDispose {}
    }

    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Gewicht", style = MaterialTheme.typography.titleLarge)
        SectionCard {
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // The field keeps half a label line free above its outline; the button starts level with the outline.
                val labelSpace = with(LocalDensity.current) { (MaterialTheme.typography.bodySmall.lineHeight / 2).toDp() }
                EntryDate(ui.entryDate, vm::pickDate, Modifier.weight(1f).fillMaxHeight().padding(top = labelSpace))
                WholeNumberField(ui.entryKg, vm::setKg, "Gewicht", "kg", Modifier.weight(1f), onDone = { vm.save() })
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.save() }, enabled = !ui.busy && parseWhole(ui.entryKg) != null) { Text("Speichern") }
                if (ui.existingKg != null) {
                    TextButton(onClick = { confirmDelete = true }, enabled = !ui.busy) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
                }
                if (ui.entryDate != LocalDate.now()) {
                    Spacer(Modifier.weight(1f))
                    TodayButton(enabled = !ui.busy) { vm.pickDate(LocalDate.now()) }
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ranges.forEach { (days, label) ->
                FilterChip(selected = ui.days == days, onClick = { vm.setRange(days) }, label = { Text(label) })
            }
        }
        LoadContent(ui.data, onRetry = { vm.load() }) { s ->
            Kpis(s, onOpenSettings)
            SectionCard {
                WeightChart(s.points, s.targetKg, if (ui.days > 0) s.from else null, if (ui.days > 0) s.to else null)
                Caption("Linie: Mittel der letzten 7 Tage · Punkte: einzelne Tage")
            }
            if (s.points.isNotEmpty()) {
                var all by rememberSaveable { mutableStateOf(false) }
                val today = LocalDate.now()
                SectionCard(padding = 0.dp) {
                    s.points.asReversed().take(if (all) Int.MAX_VALUE else LIST_ROWS).forEachIndexed { i, p ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                vm.edit(p)
                                // The entry card is far above on a phone.
                                scope.launch { scroll.animateScrollTo(0) }
                            }.padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Text(Format.day(p.date, today), Modifier.weight(1f))
                            Text("${p.kg} kg", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (!all && s.points.size > LIST_ROWS) {
                        TextButton(onClick = { all = true }, modifier = Modifier.fillMaxWidth()) { Text("Alle ${s.points.size} Einträge anzeigen") }
                    }
                }
            }
        }
    }

    ui.implausible?.let {
        ConfirmDialog(
            "Gewicht prüfen", "${it.kg} kg weicht stark vom letzten Gewicht (${it.reference} kg) ab. Trotzdem speichern?", "Speichern",
            onConfirm = { vm.save(force = true) }, onDismiss = vm::dismissImplausible, destructive = false,
        )
    }
    if (confirmDelete) {
        ConfirmDialog(
            "Gewicht löschen?", "Das Gewicht vom ${Format.day(ui.entryDate, LocalDate.now())} wird gelöscht.", "Löschen",
            onConfirm = vm::delete, onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun Caption(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))

/** The entry's day, outlined like the field beside it; a date picker up to today. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EntryDate(date: LocalDate, onPick: (LocalDate) -> Unit, modifier: Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(
        onClick = { open = true },
        modifier = modifier,
        shape = OutlinedTextFieldDefaults.shape,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        contentPadding = PaddingValues(horizontal = 12.dp),
    ) {
        Icon(Icons.Outlined.CalendarMonth, null, Modifier.size(18.dp))
        Text(Format.day(date, LocalDate.now()), Modifier.padding(start = 8.dp), maxLines = 1)
    }
    if (!open) return
    // The picker works in UTC milliseconds.
    val todayMillis = LocalDate.now().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val state = rememberDatePickerState(
        initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayMillis
            override fun isSelectableYear(year: Int) = year in 2000..LocalDate.now().year
        },
    )
    DatePickerDialog(
        onDismissRequest = { open = false },
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                open = false
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Abbrechen") } },
    ) { DatePicker(state) }
}

@Composable
private fun Kpis(s: WeightStats, onOpenSettings: () -> Unit) {
    val latestKg = s.latest?.kg
    val gap = 8.dp
    BoxWithConstraints {
        // Three equal columns; the last figure takes two of them. The cards of a row are as high as its highest.
        val column = (maxWidth - gap * 2) / 3
        val cell = Modifier.width(column).fillMaxHeight()
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                Kpi("Aktuell", latestKg?.let { "$it kg" } ?: "–", cell, sub = s.latest?.let { Format.day(it.date, LocalDate.now()) })
                Kpi("7 Tage", s.changeWeek?.let(Format::delta) ?: "–", cell, color = trendColor(changeTrend(s.changeWeek, latestKg, s.targetKg)))
                Kpi("30 Tage", s.changeMonth?.let(Format::delta) ?: "–", cell, color = trendColor(changeTrend(s.changeMonth, latestKg, s.targetKg)))
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                Kpi(
                    "Ziel", s.targetKg?.let { "$it kg" } ?: "–", cell,
                    sub = s.toTarget?.let(Format::toTarget),
                    onClick = if (s.targetKg == null) onOpenSettings else null,
                    action = if (s.targetKg == null) "festlegen" else null,
                )
                val average = s.average
                Kpi(
                    "Min · Ø · Max",
                    if (s.min != null && average != null) "${s.min} · ${Format.decimal(average)} · ${s.max}" else "–",
                    Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun trendColor(trend: Trend): Color = when (trend) {
    Trend.Good -> good
    Trend.Bad -> bad
    Trend.Neutral -> MaterialTheme.colorScheme.onSurface
}

@Composable
private fun Kpi(
    label: String,
    value: String,
    modifier: Modifier,
    sub: String? = null,
    color: Color = MaterialTheme.colorScheme.onSurface,
    onClick: (() -> Unit)? = null,
    action: String? = null,
) {
    SectionCard(modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier), padding = 12.dp) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
        sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
        action?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
    }
}
