package dev.welles.weighttracker.estimate

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.viewModelScope
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.Estimate
import dev.welles.weighttracker.data.EstimateImage
import dev.welles.weighttracker.data.EstimateRequest
import dev.welles.weighttracker.data.MealInput
import dev.welles.weighttracker.data.QuestionAnswer
import dev.welles.weighttracker.data.WeightTrackerApi
import dev.welles.weighttracker.ui.BaseViewModel
import dev.welles.weighttracker.ui.parseWhole
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.Base64
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A photo ready for the upload (scaled JPEG) with a small preview. */
class Photo(val id: Long, val jpeg: ByteArray, val preview: ImageBitmap)

data class EstimateUi(
    val description: String = "",
    val photos: List<Photo> = emptyList(),
    val loadingPhotos: Boolean = false,
    /** The AI is working. */
    val running: Boolean = false,
    val estimate: Estimate? = null,
    val answers: List<String> = emptyList(),
    /** The answers sent in the round that brought [estimate]: a later correction (no new questions) sends them again. */
    val answered: List<QuestionAnswer> = emptyList(),
    val correction: String = "",
    val title: String = "",
    val calories: String = "",
    val saving: Boolean = false,
    /** The saved dish's title: the screen closes (as state, so that it also happens after a rotation meanwhile). */
    val saved: String? = null,
    val error: String? = null,
) {
    val canEstimate get() = !running && !loadingPhotos && (description.isNotBlank() || photos.isNotEmpty())
    val canRefine get() = !running && estimate != null && (answers.any { it.isNotBlank() } || correction.isNotBlank())
    val canAccept get() = !running && !saving && saved == null && estimate != null && title.isNotBlank() && parseWhole(calories) != null
}

/**
 * The request of a later round, as the web app's EstimateDialog: the answers to the questions (without new questions
 * those of the round before), the correction, and the proposal with the user's title and calories, so that the AI does
 * not overwrite them.
 */
fun refineRequest(ui: EstimateUi, images: List<EstimateImage>?): EstimateRequest {
    val estimate = requireNotNull(ui.estimate) { "No proposal to refine" }
    val answers = estimate.questions.mapIndexed { i, q -> QuestionAnswer(q, ui.answers.getOrElse(i) { "" }.trim()) }.ifEmpty { ui.answered }
    val previous = estimate.copy(title = ui.title.trim().ifBlank { estimate.title }, calories = parseWhole(ui.calories) ?: estimate.calories)
    return EstimateRequest(ui.description.trim().ifBlank { null }, images, answers.ifEmpty { null }, previous, ui.correction.trim().ifBlank { null })
}

/**
 * Entering a dish with the AI: describe it and/or add photos, get a proposal (maybe with questions), answer and/or
 * correct, accept. The server keeps no state, so each round sends everything again; nothing is saved before
 * "Übernehmen".
 */
class EstimateViewModel(private val api: WeightTrackerApi, private val date: LocalDate) : BaseViewModel() {
    private val _ui = MutableStateFlow(EstimateUi())
    val ui: StateFlow<EstimateUi> = _ui.asStateFlow()

    private var job: Job? = null

    /** The file the camera app is writing into; kept here as the activity may be recreated meanwhile. */
    var cameraFile: File? = null

    fun setDescription(text: String) = _ui.update { it.copy(description = text.take(MAX_DESCRIPTION)) }
    fun setAnswer(index: Int, text: String) = _ui.update { s ->
        s.copy(answers = s.answers.toMutableList().also { if (index in it.indices) it[index] = text.take(MAX_ANSWER) })
    }
    fun setCorrection(text: String) = _ui.update { it.copy(correction = text.take(MAX_ANSWER)) }
    fun setTitle(text: String) = _ui.update { it.copy(title = text.take(200)) }
    fun setCalories(text: String) = _ui.update { it.copy(calories = text) }
    fun removePhoto(photo: Photo) = _ui.update { s -> s.copy(photos = s.photos.filter { it.id != photo.id }) }

    /** Adds photos (camera or gallery) scaled down; beyond [MAX_PHOTOS] they are ignored. */
    fun addPhotos(context: Context, uris: List<Uri>, deleteAfter: File? = null) {
        if (uris.isEmpty()) {
            deleteAfter?.delete()
            return
        }
        viewModelScope.launch {
            _ui.update { it.copy(loadingPhotos = true, error = null) }
            try {
                for (uri in uris.take(MAX_PHOTOS - _ui.value.photos.size)) {
                    val jpeg = loadScaledJpeg(context, uri)
                    val preview = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = 4 })
                        ?: throw IOException("Unreadable photo")
                    _ui.update { it.copy(photos = (it.photos + Photo(System.nanoTime(), jpeg, preview.asImageBitmap())).take(MAX_PHOTOS)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // IOException, or the decoder's DecodeException / IllegalArgumentException for a broken file.
                _ui.update { it.copy(error = "Das Foto konnte nicht gelesen werden.") }
            } finally {
                deleteAfter?.delete()
                _ui.update { it.copy(loadingPhotos = false) }
            }
        }
    }

    fun estimate() {
        val s = _ui.value
        if (!s.canEstimate) return
        run(EstimateRequest(s.description.trim().ifBlank { null }, images()))
    }

    /** A later round: the answers and/or the correction together with the proposal as edited. */
    fun refine() {
        val s = _ui.value
        if (!s.canRefine) return
        run(refineRequest(s, images()))
    }

    private fun images() = _ui.value.photos.map { EstimateImage(Base64.getEncoder().encodeToString(it.jpeg)) }.ifEmpty { null }

    private fun run(request: EstimateRequest) {
        job?.cancel()
        _ui.update { it.copy(running = true, error = null) }
        job = viewModelScope.launch {
            try {
                val estimate = api.estimate(request)
                _ui.update {
                    it.copy(
                        estimate = estimate,
                        answers = List(estimate.questions.size) { "" },
                        answered = request.answers.orEmpty(),
                        correction = "",
                        title = estimate.title,
                        calories = estimate.calories.toString(),
                    )
                }
            } catch (e: ApiException) {
                _ui.update { it.copy(error = e.message) }
            } finally {
                _ui.update { it.copy(running = false) }
            }
        }
    }

    /** Stops waiting for the AI; what was there before stays. */
    fun cancel() {
        job?.cancel()
    }

    /** Saves the dish with the (possibly corrected) title and calories and the AI's rating; then [EstimateUi.saved]. */
    fun accept() {
        val s = _ui.value
        val estimate = s.estimate ?: return
        val calories = parseWhole(s.calories) ?: return
        if (!s.canAccept) return
        val title = s.title.trim()
        write(
            { busy -> _ui.update { it.copy(saving = busy) } },
            { api.addMeal(MealInput(date, title, calories, estimate.healthScore, estimate.healthReason)) },
            { _ui.update { it.copy(saved = title) } },
        )
    }

    override fun onCleared() {
        cameraFile?.delete()
    }

    private companion object {
        const val MAX_DESCRIPTION = 2000
        const val MAX_ANSWER = 500
    }
}
