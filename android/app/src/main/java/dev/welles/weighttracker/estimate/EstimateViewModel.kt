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
import dev.welles.weighttracker.data.EstimateItem
import dev.welles.weighttracker.data.EstimateRequest
import dev.welles.weighttracker.data.MAX_REMOVED
import dev.welles.weighttracker.data.MealInput
import dev.welles.weighttracker.data.QuestionAnswer
import dev.welles.weighttracker.data.WeightTrackerApi
import dev.welles.weighttracker.ui.AmountInput
import dev.welles.weighttracker.ui.BaseViewModel
import dev.welles.weighttracker.ui.Format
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

/**
 * A dish of the proposal as the user edits it: [title] and [amount] as typed (the amount with its rate, null on purpose
 * after calories typed without an amount). [id] is its place in the AI's answer, stable while others are removed.
 */
@Serializable
data class ItemEdit(val id: Int, val proposed: EstimateItem, val title: String, val amount: AmountInput) {
    val valid get() = title.isNotBlank() && amount.valid

    /** The dish as edited, for the next round: a corrected title, amount or calorie count is not overwritten. */
    fun edited(): EstimateItem {
        val quantity = amount.amount
        return proposed.copy(
            title = title.trim().ifBlank { proposed.title },
            quantity = quantity ?: proposed.quantity,
            unit = if (quantity != null) amount.unitOrNull else proposed.unit,
            calories = amount.kcal ?: proposed.calories,
        )
    }

    companion object {
        fun of(id: Int, item: EstimateItem) = ItemEdit(id, item, item.title, AmountInput.of(item.quantity, item.unit, item.calories))
    }
}

/** The proposal with the user's edits, as JSON in the saved state. */
@Serializable
internal data class SavedProposal(
    val estimate: Estimate,
    val answers: List<String>,
    val answered: List<QuestionAnswer>,
    val correction: String,
    val items: List<ItemEdit>,
    val removed: List<String> = emptyList(),
    /** Counts the proposals (see [EstimateUi.round]). */
    val round: Int = 0,
) {
    fun restore(ui: EstimateUi) = ui.copy(
        estimate = estimate, answers = answers, answered = answered, correction = correction, items = items, removed = removed, round = round,
    )

    fun encode(): String = Json.encodeToString(serializer(), this)

    companion object {
        fun of(ui: EstimateUi): SavedProposal? =
            ui.estimate?.let { SavedProposal(it, ui.answers, ui.answered, ui.correction, ui.items, ui.removed, ui.round) }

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
    /** The proposal's dishes as edited, without those removed; at least one while there is a proposal. */
    val items: List<ItemEdit> = emptyList(),
    /** Titles of the dishes removed in any round: the AI must not bring them back. */
    val removed: List<String> = emptyList(),
    val saving: Boolean = false,
    /** What was saved, for the snackbar: the screen closes (as state, so that it also happens after a rotation meanwhile). */
    val saved: String? = null,
    val error: String? = null,
    /** Counts the proposals: each starts with its cards closed, also one with the same values as the one before. */
    val round: Int = 0,
) {
    val canEstimate get() = !running && !loadingPhotos && (description.isNotBlank() || photos.isNotEmpty())
    val canRefine get() = !running && estimate != null && (answers.any { it.isNotBlank() } || correction.isNotBlank())
    val canAccept get() = !running && !saving && saved == null && estimate != null && items.isNotEmpty() && items.all { it.valid }

    /** Leaves a dish of several out (the last one stays, and none while the AI works), remembering its title. */
    fun without(id: Int): EstimateUi {
        val item = items.find { it.id == id }
        return if (item == null || items.size <= 1 || running) this else copy(items = items - item, removed = removed + item.proposed.title)
    }

    /** The sum of the dishes; null while one has no valid calories. */
    val totalCalories: Int? get() = items.map { it.amount.kcal ?: return null }.sum()
}

/**
 * The request of a later round, as the web app's EstimateDialog: the answers to the questions (without new questions
 * those of the round before), the correction, the dishes with the user's titles, amounts and calories, so that the AI
 * does not overwrite them, and those removed, so that it does not bring them back.
 */
fun refineRequest(ui: EstimateUi, images: List<EstimateImage>?): EstimateRequest {
    val estimate = requireNotNull(ui.estimate) { "No proposal to refine" }
    val answers = estimate.questions.mapIndexed { i, q -> QuestionAnswer(q, ui.answers.getOrElse(i) { "" }.trim()) }.ifEmpty { ui.answered }
    val previous = estimate.copy(items = ui.items.map { it.edited() })
    return EstimateRequest(
        ui.description.trim().ifBlank { null }, images, answers.ifEmpty { null }, previous, ui.correction.trim().ifBlank { null },
        ui.removed.takeLast(MAX_REMOVED).ifEmpty { null },
    )
}

/** The snackbar after saving: the dish with its amount, or how many. */
fun savedMessage(meals: List<MealInput>): String =
    meals.singleOrNull()?.let { "„${Format.label(it.quantity, it.unit, it.title)}“ eingetragen" } ?: "${meals.size} Gerichte eingetragen"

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
    fun setTitle(id: Int, text: String) = updateItem(id) { it.copy(title = text.take(200)) }
    fun setAmount(id: Int, amount: AmountInput) = updateItem(id) { it.copy(amount = amount) }

    private fun updateItem(id: Int, change: (ItemEdit) -> ItemEdit) = _ui.update { s ->
        s.copy(items = s.items.map { if (it.id == id) change(it) else it })
    }

    /** Leaves a dish of several out (the last one stays); the next round tells the AI not to bring it back. */
    fun removeItem(id: Int) = _ui.update { it.without(id) }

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
                        items = estimate.items.mapIndexed { i, item -> ItemEdit.of(i, item) },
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

    /**
     * Saves the dishes, each with its (possibly corrected) title, amount and calories and the AI's rating, all together;
     * then [EstimateUi.saved].
     */
    fun accept() {
        val s = _ui.value
        if (!s.canAccept) return
        val meals = s.items.map {
            MealInput(date, it.title.trim(), it.amount.kcal ?: return, it.proposed.healthScore, it.proposed.healthReason, it.amount.amount ?: return, it.amount.unitOrNull)
        }
        write(
            { busy -> _ui.update { it.copy(saving = busy) } },
            { api.addMeals(meals) },
            { _ui.update { it.copy(saved = savedMessage(meals)) } },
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
