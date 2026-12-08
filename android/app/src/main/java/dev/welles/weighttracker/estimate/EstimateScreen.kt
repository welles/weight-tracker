package dev.welles.weighttracker.estimate

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.weighttracker.ui.Messages
import dev.welles.weighttracker.ui.Smiley
import dev.welles.weighttracker.ui.WholeNumberField

/** The AI flow as its own screen (camera and gallery need room); [onSaved] gets the saved dish's title. */
@OptIn(ExperimentalMaterial3Api::class)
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Gericht eintragen") },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Abbrechen") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
                    Button(onClick = vm::estimate, enabled = ui.canEstimate, modifier = Modifier.fillMaxWidth()) { Text("Schätzen") }
                }
                else -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Smiley(estimate.healthScore.toDouble(), size = 36.dp)
                        Text(estimate.healthReason, style = MaterialTheme.typography.bodyMedium)
                    }
                    OutlinedTextField(ui.title, vm::setTitle, label = { Text("Titel") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    WholeNumberField(ui.calories, vm::setCalories, "Kalorien", "kcal", Modifier.fillMaxWidth())
                    if (estimate.basis.isNotBlank()) {
                        Text(estimate.basis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (estimate.questions.isNotEmpty()) {
                        Text("Rückfragen – mit Antwort wird die Schätzung genauer", style = MaterialTheme.typography.titleSmall)
                        estimate.questions.forEachIndexed { i, question ->
                            // The question as text, not as label: a long one would run into the heading.
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(question, style = MaterialTheme.typography.bodyMedium)
                                OutlinedTextField(
                                    ui.answers.getOrElse(i) { "" }, { vm.setAnswer(i, it) },
                                    placeholder = { Text("Antwort") }, modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                    // A correction with and without questions, e.g. "es war die doppelte Menge".
                    OutlinedTextField(
                        ui.correction, vm::setCorrection,
                        label = { Text("Stimmt etwas nicht?") },
                        placeholder = { Text("z. B. es war die doppelte Menge") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(onClick = vm::refine, enabled = ui.canRefine) {
                        Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                        Text(if (estimate.questions.isNotEmpty()) "Mit Antworten neu schätzen" else "Neu schätzen", Modifier.padding(start = 8.dp))
                    }
                    Button(onClick = vm::accept, enabled = ui.canAccept, modifier = Modifier.fillMaxWidth()) { Text("Übernehmen") }
                }
            }
            ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}
