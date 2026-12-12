package dev.welles.weighttracker.estimate

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.Estimate
import dev.welles.weighttracker.data.EstimateImage
import dev.welles.weighttracker.data.EstimateRequest
import dev.welles.weighttracker.data.MealInput
import dev.welles.weighttracker.data.QuestionAnswer
import dev.welles.weighttracker.data.WeightTrackerApi
import dev.welles.weighttracker.ui.AmountInput
import dev.welles.weighttracker.ui.BaseViewModel
import dev.welles.weighttracker.ui.Format
import dev.welles.weighttracker.ui.parseWhole
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.Base64
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The proposal with the user's edits, as JSON in the saved state. */
@Serializable
internal data class SavedProposal(
    val estimate: Estimate,
    val answers: List<String>,
    val answered: List<QuestionAnswer>,
    val correction: String,
    val title: String,
    /** The amount as typed, with its rate (null on purpose after calories typed without an amount). */
    val amount: AmountInput? = null,
    /** Only in a proposal saved by a version without amounts: the calories of the whole dish, one piece. */
    val calories: String = "",
    /** Counts the proposals (see [EstimateUi.round]). */
    val round: Int = 0,
) {
    fun restore(ui: EstimateUi) = ui.copy(
        estimate = estimate, answers = answers, answered = answered, correction = correction, title = title,
        amount = amount ?: AmountInput("1", "", calories, parseWhole(calories)?.toDouble()), round = round,
    )

    fun encode(): String = Json.encodeToString(serializer(), this)

    companion object {
        fun of(ui: EstimateUi): SavedProposal? =
            ui.estimate?.let { SavedProposal(it, ui.answers, ui.answered, ui.correction, ui.title, ui.amount, round = ui.round) }

        /** Null for an unreadable one (e.g. from an older version of the app). */
        fun decode(text: String): SavedProposal? = runCatching { Json.decodeFromString(serializer(), text) }.getOrNull()
    }
}

/** A photo ready for the upload (scaled JPEG, also in [file] for a restored estimate) with a small preview. */
class Photo(val file: File, val jpeg: ByteArray, val preview: ImageBitmap)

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
    val amount: AmountInput = AmountInput(),
    val saving: Boolean = false,
    /** The saved dish's title: the screen closes (as state, so that it also happens after a rotation meanwhile). */
    val saved: String? = null,
    val error: String? = null,
    /** Counts the proposals: each starts with its cards closed, also one with the same values as the one before. */
    val round: Int = 0,
) {
    val canEstimate get() = !running && !loadingPhotos && (description.isNotBlank() || photos.isNotEmpty())
    val canRefine get() = !running && estimate != null && (answers.any { it.isNotBlank() } || correction.isNotBlank())
    val canAccept get() = !running && !saving && saved == null && estimate != null && title.isNotBlank() && amount.valid
}

/**
 * The request of a later round, as the web app's EstimateDialog: the answers to the questions (without new questions
 * those of the round before), the correction, and the proposal with the user's title, amount and calories, so that
 * the AI does not overwrite them.
 */
fun refineRequest(ui: EstimateUi, images: List<EstimateImage>?): EstimateRequest {
    val estimate = requireNotNull(ui.estimate) { "No proposal to refine" }
    val answers = estimate.questions.mapIndexed { i, q -> QuestionAnswer(q, ui.answers.getOrElse(i) { "" }.trim()) }.ifEmpty { ui.answered }
    val quantity = ui.amount.amount
    val previous = estimate.copy(
        title = ui.title.trim().ifBlank { estimate.title },
        quantity = quantity ?: estimate.quantity,
        unit = if (quantity != null) ui.amount.unitOrNull else estimate.unit,
        calories = ui.amount.kcal ?: estimate.calories,
    )
    return EstimateRequest(ui.description.trim().ifBlank { null }, images, answers.ifEmpty { null }, previous, ui.correction.trim().ifBlank { null })
}

/**
 * Entering a dish with the AI: describe it and/or add photos, get a proposal (maybe with questions), answer and/or
 * correct, accept. The server keeps no state, so each round sends everything again; nothing is saved before
 * "Übernehmen".
 */
class EstimateViewModel(
    private val api: WeightTrackerApi,
    private val date: LocalDate,
    private val state: SavedStateHandle,
) : BaseViewModel() {
    // Android may end the app while the camera app is in front, or while the app waits in the background: the
    // description, the photos (as files in the cache, see sweepPhotos) and the proposal with its edits survive that
    // in the saved state.
    private val _ui = MutableStateFlow(
        (state.get<String>(PROPOSAL)?.let(SavedProposal::decode)?.restore(EstimateUi()) ?: EstimateUi())
            .copy(description = state[DESCRIPTION] ?: ""),
    )
    val ui: StateFlow<EstimateUi> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            _ui.map(SavedProposal::of).distinctUntilChanged().collect { state[PROPOSAL] = it?.encode() }
        }
    }

    private var job: Job? = null
    private val restore: Job? = state.get<List<String>>(PHOTOS)?.takeIf { it.isNotEmpty() }?.let { paths ->
        viewModelScope.launch {
            _ui.update { it.copy(loadingPhotos = true) }
            val restored = withContext(Dispatchers.IO) {
                paths.map(::File).mapNotNull { file ->
                    // The cache may have been cleared meanwhile.
                    val jpeg = runCatching { file.readBytes() }.getOrNull() ?: return@mapNotNull null
                    preview(jpeg)?.let { Photo(file, jpeg, it) }
                }
            }
            _ui.update { it.copy(photos = restored + it.photos, loadingPhotos = false) }
            savePhotos()
        }
    }

    /** The file the camera app is writing into; in the saved state, as the app may be ended meanwhile. */
    var cameraFile: File?
        get() = state.get<String>(CAMERA_FILE)?.let(::File)
        set(value) {
            state[CAMERA_FILE] = value?.path
        }

    fun setDescription(text: String) {
        val description = text.take(MAX_DESCRIPTION)
        state[DESCRIPTION] = description
        _ui.update { it.copy(description = description) }
    }
    fun setAnswer(index: Int, text: String) = _ui.update { s ->
        s.copy(answers = s.answers.toMutableList().also { if (index in it.indices) it[index] = text.take(MAX_ANSWER) })
    }
    fun setCorrection(text: String) = _ui.update { it.copy(correction = text.take(MAX_ANSWER)) }
    fun setTitle(text: String) = _ui.update { it.copy(title = text.take(200)) }
    fun setAmount(amount: AmountInput) = _ui.update { it.copy(amount = amount) }
    fun removePhoto(photo: Photo) {
        _ui.update { s -> s.copy(photos = s.photos.filter { it.file != photo.file }) }
        savePhotos()
        photo.file.delete()
    }

    private fun savePhotos() {
        state[PHOTOS] = ArrayList(_ui.value.photos.map { it.file.path })
    }

    /** Adds photos (camera or gallery) scaled down; beyond [MAX_PHOTOS] they are ignored. */
    fun addPhotos(context: Context, uris: List<Uri>, deleteAfter: File? = null) {
        if (uris.isEmpty()) {
            deleteAfter?.delete()
            return
        }
        viewModelScope.launch {
            _ui.update { it.copy(loadingPhotos = true, error = null) }
            try {
                // A camera photo after the app was ended comes with the restored ones: count those first.
                restore?.join()
                // The picker always allows MAX_PHOTOS: with photos there already, say what was left out (as the web app).
                val free = MAX_PHOTOS - _ui.value.photos.size
                if (uris.size > free) _ui.update { it.copy(error = "Höchstens $MAX_PHOTOS Fotos – die übrigen wurden weggelassen.") }
                for (uri in uris.take(free)) {
                    val jpeg = loadScaledJpeg(context, uri)
                    val preview = preview(jpeg) ?: throw IOException("Unreadable photo")
                    val photo = Photo(savePhoto(context, jpeg), jpeg, preview)
                    _ui.update { it.copy(photos = it.photos + photo) }
                    savePhotos()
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
                        round = it.round + 1,
                        answers = List(estimate.questions.size) { "" },
                        answered = request.answers.orEmpty(),
                        correction = "",
                        title = estimate.title,
                        amount = AmountInput.of(estimate.quantity, estimate.unit, estimate.calories),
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

    /** Saves the dish with the (possibly corrected) title, amount and calories and the AI's rating; then [EstimateUi.saved]. */
    fun accept() {
        val s = _ui.value
        val estimate = s.estimate ?: return
        val calories = s.amount.kcal ?: return
        val quantity = s.amount.amount ?: return
        val unit = s.amount.unitOrNull
        if (!s.canAccept) return
        val title = s.title.trim()
        write(
            { busy -> _ui.update { it.copy(saving = busy) } },
            { api.addMeal(MealInput(date, title, calories, estimate.healthScore, estimate.healthReason, quantity, unit)) },
            { _ui.update { it.copy(saved = Format.label(quantity, unit, title)) } },
        )
    }

    override fun onCleared() {
        // Closed or saved: the files are not needed any more (when the app is ended instead, this is not called).
        cameraFile?.delete()
        _ui.value.photos.forEach { it.file.delete() }
    }

    private fun preview(jpeg: ByteArray): ImageBitmap? =
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = 4 })?.asImageBitmap()

    private companion object {
        const val MAX_DESCRIPTION = 2000
        const val MAX_ANSWER = 500
        const val DESCRIPTION = "description"
        const val PHOTOS = "photos"
        const val CAMERA_FILE = "cameraFile"
        const val PROPOSAL = "proposal"
    }
}
