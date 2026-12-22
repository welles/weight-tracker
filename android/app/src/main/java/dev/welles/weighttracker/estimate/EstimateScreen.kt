package dev.welles.weighttracker.estimate

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.weighttracker.data.Estimate
import dev.welles.weighttracker.ui.AmountFields
import dev.welles.weighttracker.ui.Format
import dev.welles.weighttracker.ui.Messages
import dev.welles.weighttracker.ui.SectionCard
import dev.welles.weighttracker.ui.Smiley

/** The AI flow as its own screen (camera and gallery need room); [onSaved] gets the message of what was saved. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EstimateScreen(vm: EstimateViewModel, onClose: () -> Unit, onSaved: (String) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    Messages(vm)
    val saved by rememberUpdatedState(onSaved)
    LaunchedEffect(ui.saved) { ui.saved?.let { saved(it) } }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = vm.cameraFile ?: return@rememberLauncherForActivityResult
        vm.cameraFile = null
        if (taken) vm.addPhotos(context, listOf(FileProvider.getUriForFile(context, "${context.packageName}.photos", file)), deleteAfter = file)
        else file.delete()
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PHOTOS)) { uris ->
        vm.addPhotos(context, uris)
    }

    // Back while the AI works stops it first.
    BackHandler(enabled = ui.running) { vm.cancel() }

    // What of a proposal is open, kept while the AI works on it (a failed or cancelled round returns to it as it was);
    // each new proposal starts closed. The dishes' own (fields, reckoning) are in their cards.
    val correcting = rememberSaveable(ui.round) { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Gericht eintragen") },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Abbrechen") } },
            )
        },
        // The main action stays in reach however long the proposal is. While a proposal is corrected the keyboard gets the
        // room; "Schätzen" rises with it (the description is all there is to type).
        bottomBar = {
            if (!ui.running && !(ui.estimate != null && WindowInsets.isImeVisible)) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Box(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
                        if (ui.estimate == null) {
                            Button(onClick = vm::estimate, enabled = ui.canEstimate, modifier = Modifier.fillMaxWidth()) { Text("Schätzen") }
                        } else {
                            Button(onClick = vm::accept, enabled = ui.canAccept, modifier = Modifier.fillMaxWidth()) {
                                Text(if (ui.items.size > 1) "${ui.items.size} Gerichte übernehmen" else "Übernehmen")
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            // A bottom bar above the keyboard is consumed, not added twice.
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val estimate = ui.estimate
            when {
                ui.running -> Column(
                    Modifier.fillMaxWidth().padding(vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    CircularProgressIndicator()
                    Text(
                        "Die KI schätzt … das kann bis zu einer Minute dauern.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    OutlinedButton(onClick = vm::cancel) { Text("Abbrechen") }
                }
                estimate == null -> {
                    OutlinedTextField(
                        ui.description, vm::setDescription,
                        label = { Text("Was hast du gegessen?") },
                        placeholder = { Text("z. B. zwei Scheiben Vollkornbrot mit Gouda und Gurke") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (ui.photos.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ui.photos.forEach { photo ->
                                Box {
                                    Image(
                                        photo.preview, "Foto",
                                        Modifier.size(96.dp).clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Crop,
                                    )
                                    IconButton(
                                        onClick = { vm.removePhoto(photo) },
                                        modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(28.dp)
                                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), CircleShape),
                                    ) { Icon(Icons.Default.Close, "Foto entfernen", Modifier.size(16.dp)) }
                                }
                            }
                        }
                    }
                    if (ui.photos.size < MAX_PHOTOS) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = {
                                val file = newCameraFile(context)
                                vm.cameraFile = file
                                camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.photos", file))
                            }, enabled = !ui.loadingPhotos) {
                                Icon(Icons.Outlined.PhotoCamera, null, Modifier.size(18.dp))
                                Text("Kamera", Modifier.padding(start = 8.dp))
                            }
                            OutlinedButton(onClick = {
                                gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }, enabled = !ui.loadingPhotos) {
                                Icon(Icons.Outlined.PhotoLibrary, null, Modifier.size(18.dp))
                                Text("Galerie", Modifier.padding(start = 8.dp))
                            }
                            if (ui.loadingPhotos) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                    }
                    Text(
                        "Gericht, Verpackung oder Nährwerttabelle – bis zu $MAX_PHOTOS Fotos.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    val several = ui.items.size > 1
                    if (several) {
                        // Several dishes, each entered on its own: their sum first.
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${ui.items.size} Gerichte", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            Text(
                                "${ui.totalCalories?.let(Format::number) ?: "–"} kcal",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    ui.items.forEach { item ->
                        // Keyed by the dish: its open fields stay with it when another one is removed.
                        key(item.id) { ResultCard(item, several, ui.round, vm) }
                    }
                    RefineCard(ui, estimate, vm, correcting)
                }
            }
            ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

/**
 * A dish of the proposal at a glance: title and calories large, the amount right under them (− / + for half a pizza),
 * the rating with its reason, the AI's reckoning only on request. Title and calories open with "Anpassen", and stay
 * open while they hold no dish that could be saved. One of [several] can be removed with its ×.
 */
@Composable
private fun ResultCard(item: ItemEdit, several: Boolean, round: Int, vm: EstimateViewModel) {
    val proposed = item.proposed
    // Kept while the AI works on the proposal; each new one starts closed.
    var editing by rememberSaveable(round) { mutableStateOf(false) }
    var showBasis by rememberSaveable(round) { mutableStateOf(false) }
    // Only what is hidden while closed: an invalid amount is in view anyway ("Übernehmen" waits for it all the same).
    val mustEdit = item.title.isBlank() || item.amount.kcal == null
    // Fields opened for a dish that cannot be saved stay open, not closing on the keystroke that makes it valid.
    LaunchedEffect(mustEdit) { if (mustEdit) editing = true }
    val open = editing || mustEdit
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                item.title.ifBlank { proposed.title },
                style = if (several) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Column(Modifier.padding(start = 16.dp), horizontalAlignment = Alignment.End) {
                Text(
                    item.amount.kcal?.let(Format::number) ?: "–",
                    style = if (several) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text("kcal", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (several) {
                IconButton(onClick = { vm.removeItem(item.id) }, modifier = Modifier.align(Alignment.Top).padding(start = 4.dp).size(32.dp)) {
                    Icon(Icons.Default.Close, "Gericht entfernen", Modifier.size(18.dp))
                }
            }
        }
        Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // The amount always: the calories above follow it. Its calories field only with the other fields.
            AmountFields(item.amount, showCalories = open, onChange = { vm.setAmount(item.id, it) })
            AnimatedVisibility(open) {
                OutlinedTextField(
                    item.title, { vm.setTitle(item.id, it) },
                    label = { Text("Titel") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Smiley(proposed.healthScore.toDouble(), size = 28.dp)
            Text(proposed.healthReason, style = MaterialTheme.typography.bodyMedium)
        }
        AnimatedVisibility(showBasis && proposed.basis.isNotBlank()) {
            Text(
                proposed.basis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            if (proposed.basis.isNotBlank()) {
                TextButton(onClick = { showBasis = !showBasis }, contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) {
                    Icon(Icons.Outlined.Info, null, Modifier.size(18.dp))
                    Text(if (showBasis) "Weniger" else "So geschätzt", Modifier.padding(start = 8.dp))
                }
            } else {
                Spacer(Modifier)
            }
            if (!mustEdit) {
                TextButton(onClick = { editing = !editing }, contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) {
                    Icon(if (editing) Icons.Default.Check else Icons.Outlined.Edit, null, Modifier.size(18.dp))
                    Text(if (editing) "Fertig" else "Anpassen", Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

/**
 * The AI's questions and a free correction, set apart from the proposal: all optional, one more round with them.
 * With questions the correction is one tap away, so that the card shows no more fields than needed.
 */
@Composable
private fun RefineCard(ui: EstimateUi, estimate: Estimate, vm: EstimateViewModel, correctingState: MutableState<Boolean>) {
    val questions = estimate.questions
    var correcting by correctingState
    val showCorrection = questions.isEmpty() || correcting || ui.correction.isNotBlank()
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(20.dp))
                Column {
                    Text(if (questions.isNotEmpty()) "Genauer schätzen" else "Stimmt etwas nicht?", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (questions.isNotEmpty()) "Optional – nur, was du weißt." else "Optional – die KI schätzt dann neu.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            questions.forEachIndexed { i, question ->
                // The question as text, not as label: a long one would be cut off.
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            Modifier.size(22.dp).background(MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.12f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Text("${i + 1}", style = MaterialTheme.typography.labelMedium) }
                        Text(question, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(
                        ui.answers.getOrElse(i) { "" }, { vm.setAnswer(i, it) },
                        placeholder = { Text("Deine Antwort") },
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            // A correction with and without questions, e.g. "es war die doppelte Menge".
            if (showCorrection) {
                OutlinedTextField(
                    ui.correction, vm::setCorrection,
                    label = if (questions.isNotEmpty()) ({ Text("Sonst noch etwas?") }) else null,
                    placeholder = { Text("z. B. es war die doppelte Menge") },
                    shape = RoundedCornerShape(12.dp),
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                if (!showCorrection) {
                    TextButton(
                        onClick = { correcting = true },
                        contentPadding = ButtonDefaults.TextButtonWithIconContentPadding,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Text("Korrigieren", Modifier.padding(start = 8.dp))
                    }
                } else {
                    Spacer(Modifier)
                }
                FilledTonalButton(
                    onClick = vm::refine, enabled = ui.canRefine,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
                ) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    Text("Neu schätzen", Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

/** Fields on the tinted card: filled with the surface, so that they read as fields. */
@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
)
