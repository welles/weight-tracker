package dev.welles.weighttracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.SentimentDissatisfied
import androidx.compose.material.icons.filled.SentimentNeutral
import androidx.compose.material.icons.filled.SentimentSatisfied
import androidx.compose.material.icons.filled.SentimentVeryDissatisfied
import androidx.compose.material.icons.filled.SentimentVerySatisfied
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.MAX_QUANTITY
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** What a screen loads: still loading, failed with a message (offline or the server's), or there. */
sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Failed(val message: String) : Load<Nothing>
    data class Loaded<T>(val value: T) : Load<T>
}

/** A ViewModel with one-off messages for the snackbar and writes that turn API errors into such messages. */
abstract class BaseViewModel : ViewModel() {
    private val _messages = Channel<String>(Channel.BUFFERED)
    private val _backgroundMessages = MutableSharedFlow<String>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Messages kept until shown; each is taken out only when the snackbar gets to it. */
    val messages: Flow<String> = _messages.receiveAsFlow()

    /** Messages for a screen on display only. */
    val backgroundMessages: Flow<String> = _backgroundMessages

    /** A message kept until the screen shows it (e.g. the result of a write, also across a rotation). */
    protected fun message(text: String) {
        _messages.trySend(text)
    }

    /**
     * A message only for a screen on display: one of a background reload (e.g. offline) is dropped when no one shows
     * it, rather than popping up stale when the tab is opened later.
     */
    protected fun backgroundMessage(text: String) {
        _backgroundMessages.tryEmit(text)
    }

    /** Runs a write; a failure becomes a message. [onDone] only on success. */
    protected fun write(onBusy: (Boolean) -> Unit = {}, block: suspend () -> Unit, onDone: () -> Unit = {}): Job = viewModelScope.launch {
        onBusy(true)
        try {
            block()
            onDone()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            message(e.message ?: "Fehler")
        } finally {
            onBusy(false)
        }
    }
}

/** The snackbar of the main screen, for the screens' messages. */
val LocalSnackbar = staticCompositionLocalOf { SnackbarHostState() }

/** Shows a ViewModel's messages in the snackbar. */
@Composable
fun Messages(viewModel: BaseViewModel) {
    val snackbar = LocalSnackbar.current
    LaunchedEffect(viewModel) {
        // Apart, not merged: merging would take the kept messages out of their channel early, and one waiting behind
        // a snackbar on display would be lost with a rotation. The snackbar queues them itself.
        launch { viewModel.messages.collect { snackbar.showSnackbar(it) } }
        launch { viewModel.backgroundMessages.collect { snackbar.showSnackbar(it) } }
    }
}

/** A loading or failed [Load] fills the screen; a loaded one shows [content]. */
@Composable
fun <T> LoadContent(load: Load<T>, onRetry: () -> Unit, content: @Composable (T) -> Unit) {
    when (load) {
        Load.Loading -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        is Load.Failed -> ErrorBox(load.message, onRetry)
        is Load.Loaded -> content(load.value)
    }
}

/** What went wrong (typically offline: the app keeps nothing locally) with "Erneut versuchen". */
@Composable
fun ErrorBox(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Outlined.CloudOff, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(message, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
        Button(onClick = onRetry) { Text("Erneut versuchen") }
    }
}

/** A card of a screen, flat on the background like the web app's. */
@Composable
fun SectionCard(modifier: Modifier = Modifier, padding: Dp = 16.dp, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(0.dp),
        border = CardDefaults.outlinedCardBorder(),
    ) {
        Column(Modifier.padding(padding), content = content)
    }
}

private val smileys = listOf(
    Icons.Filled.SentimentVeryDissatisfied,
    Icons.Filled.SentimentDissatisfied,
    Icons.Filled.SentimentNeutral,
    Icons.Filled.SentimentSatisfied,
    Icons.Filled.SentimentVerySatisfied,
)

/** The health score as a smiley: 1 sad and red … 5 happy and green; a day's mean rounded. Nothing without a score. [tint] replaces the score's color. */
@Composable
fun Smiley(score: Double?, modifier: Modifier = Modifier, size: Dp = 24.dp, tint: Color? = null) {
    if (score == null) return
    val level = smileyLevel(score)
    val label = "Gesundheit ${if (score % 1.0 == 0.0) score.toInt().toString() else Format.decimal(score)} von 5"
    Icon(smileys[level - 1], null, modifier.size(size).semantics { contentDescription = label }, tint = tint ?: ScoreColors[level - 1])
}

/** A field for a whole number (kcal, kg): digits only. */
@Composable
fun WholeNumberField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    suffix: String,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Done,
    onDone: () -> Unit = {},
) {
    OutlinedTextField(
        value = value,
        onValueChange = { text -> onValueChange(text.filter(Char::isDigit).take(6)) },
        label = { Text(label) },
        suffix = { Text(suffix) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = imeAction),
        // Done also closes the keyboard (a screen may have its main action hidden under it).
        keyboardActions = KeyboardActions(onDone = { onDone(); defaultKeyboardAction(ImeAction.Done) }),
        modifier = modifier,
    )
}

/**
 * How much of a dish: amount (− and + for a second cappuccino), a free unit ("l", "Packung"; empty = pieces) and the
 * calories of the whole of it (left out with [showCalories] false, where they are shown elsewhere); see [AmountInput].
 */
@Composable
fun AmountFields(value: AmountInput, showCalories: Boolean = true, onChange: (AmountInput) -> Unit) {
    val amount = value.amount
    val number = value.number
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = value.quantity,
                onValueChange = { onChange(value.withQuantity(it)) },
                label = { Text("Menge") },
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(textAlign = TextAlign.Center),
                leadingIcon = {
                    IconButton(onClick = { onChange(value.less()) }, enabled = number == null || number > 1) { Icon(Icons.Default.Remove, "Eins weniger") }
                },
                trailingIcon = {
                    IconButton(onClick = { onChange(value.more()) }, enabled = number == null || number < MAX_QUANTITY) { Icon(Icons.Default.Add, "Eins mehr") }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                modifier = Modifier.weight(1.4f),
            )
            OutlinedTextField(
                value = value.unit,
                onValueChange = { onChange(value.withUnit(it)) },
                label = { Text("Einheit") },
                placeholder = { Text("Stück") },
                singleLine = true,
                // The last field when the calories are left out: Done closes the keyboard.
                keyboardOptions = KeyboardOptions(imeAction = if (showCalories) ImeAction.Next else ImeAction.Done),
                modifier = Modifier.weight(1f),
            )
        }
        if (showCalories) WholeNumberField(value.calories, { onChange(value.withCalories(it)) }, "Kalorien", "kcal", Modifier.fillMaxWidth())
        val kcal = value.kcal
        // Calories per unit, where they say more than the total.
        if (amount != null && kcal != null && (amount != 1.0 || value.unitOrNull != null)) {
            Text(
                Format.perUnit(kcal / amount, value.unitOrNull),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Asks before something is deleted or saved anyway. */
@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, destructive: Boolean = true) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onConfirm() }) {
                Text(confirm, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** Back to today from another day or month; shown only away from it (in a header left of the right arrow, so that both arrows keep their place). */
@Composable
fun TodayButton(enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Heute") }
}
