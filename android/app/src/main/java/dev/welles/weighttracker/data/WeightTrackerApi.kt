package dev.welles.weighttracker.data

import java.io.IOException
import java.io.InterruptedIOException
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** A call that failed: no connection ([status] null) or an error answer of the server, with a message for the user. */
class ApiException(message: String, val status: Int? = null, cause: Throwable? = null) : IOException(message, cause) {
    val offline: Boolean get() = status == null
}

/** What a successful write changed; screens and the notifications reload on it ([WeightTrackerApi.changes]). */
enum class Change { Meals, Weights, Settings }

@Serializable
private data class ErrorBody(val error: String? = null)

/** The Weight Tracker API (`/api/v1`) behind Cloudflare Access. */
class WeightTrackerApi(
    private val client: OkHttpClient,
    private val config: () -> ServerConfig?,
) {
    // Defaults are sent (the previous proposal goes back complete), nulls are not.
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private val jsonType = "application/json".toMediaType()

    /** The estimate takes 15–60 s, more with web search: its own, patient timeouts. */
    private val slowClient by lazy { client.newBuilder().readTimeout(4, TimeUnit.MINUTES).callTimeout(5, TimeUnit.MINUTES).build() }

    private val _changes = MutableSharedFlow<Change>(extraBufferCapacity = 16)

    /**
     * Every successful write of this app; the persistent "today's calories vs goal" notification
     * refreshes itself from here.
     */
    val changes: SharedFlow<Change> = _changes.asSharedFlow()

    /** The same API against another server, e.g. to test a setup before it is saved. */
    fun withConfig(other: ServerConfig) = WeightTrackerApi(client) { other }

    private fun base(): HttpUrl = config()?.baseUrl ?: throw ApiException("Kein Server eingerichtet.")

    fun url(path: String, vararg query: Pair<String, Any?>): HttpUrl {
        val builder = base().newBuilder().addPathSegments("api/v1").addPathSegments(path)
        for ((name, value) in query) if (value != null) builder.addQueryParameter(name, value.toString())
        return builder.build()
    }

    /** A request to [url] with the service token. */
    fun request(url: HttpUrl): Request.Builder {
        val builder = Request.Builder().url(url)
        config()?.accessHeaders()?.forEach { (name, value) -> builder.header(name, value) }
        return builder
    }

    fun apkUrl(): HttpUrl = url("app/weight-tracker.apk")

    suspend fun meta(): Meta = get("meta")

    suspend fun settings(): Settings = get("settings")

    suspend fun saveSettings(settings: Settings): Settings = put("settings", settings, Change.Settings)

    suspend fun weights(from: LocalDate, to: LocalDate): List<WeightEntry> = get("weights", "from" to from, "to" to to)

    suspend fun setWeight(date: LocalDate, kg: Int): WeightEntry = put("weights/$date", WeightBody(kg), Change.Weights)

    /** False if the day had no weight (any more). */
    suspend fun deleteWeight(date: LocalDate): Boolean = delete("weights/$date", Change.Weights)

    /** [days] 30, 90, 365 … or 0 for everything up to [to], the phone's today. */
    suspend fun weightStats(days: Int, to: LocalDate): WeightStats = get("weights/stats", "days" to days, "to" to to)

    suspend fun day(date: LocalDate): Day = get("days/$date")

    suspend fun addMeal(meal: MealInput): Meal = decode(send(request(url("meals")).post(body(meal)).build()), Change.Meals)

    /** The dishes of an AI proposal, saved together: all or none, so that a retry does not enter some twice. */
    suspend fun addMeals(meals: List<MealInput>): List<Meal> = decode(send(request(url("meals/batch")).post(body(meals)).build()), Change.Meals)

    suspend fun meal(id: Int): Meal = get("meals/$id")

    suspend fun updateMeal(id: Int, meal: MealInput): Meal = put("meals/$id", meal, Change.Meals)

    /** False if the dish was gone already. */
    suspend fun deleteMeal(id: Int): Boolean = delete("meals/$id", Change.Meals)

    suspend fun calendar(year: Int, month: Int): CalendarMonth = get("calendar/$year/$month")

    /** The last [count] calendar weeks up to the one of [to], oldest first. */
    suspend fun weeks(count: Int, to: LocalDate): List<Week> = get("weeks", "count" to count, "to" to to)

    /** The AI's proposal; nothing is saved. Cancelling the coroutine cancels the request. */
    suspend fun estimate(request: EstimateRequest): Estimate =
        decode(send(request(url("estimate")).post(body(request)).build(), slowClient), null)

    private suspend inline fun <reified T> get(path: String, vararg query: Pair<String, Any?>): T =
        decode(send(request(url(path, *query)).build()), null)

    private suspend inline fun <reified B, reified T> put(path: String, value: B, change: Change): T =
        decode(send(request(url(path)).put(body(value)).build()), change)

    private suspend fun delete(path: String, change: Change): Boolean {
        val deleted = try {
            send(request(url(path)).delete().build())
            true
        } catch (e: ApiException) {
            if (e.status != 404) throw e
            false
        }
        _changes.tryEmit(change)
        return deleted
    }

    private inline fun <reified T> body(value: T) = json.encodeToString(serializer<T>(), value).toRequestBody(jsonType)

    private inline fun <reified T> decode(text: String, change: Change?): T {
        val value = decode(serializer<T>(), text)
        if (change != null) _changes.tryEmit(change)
        return value
    }

    private fun <T> decode(serializer: KSerializer<T>, text: String): T = try {
        json.decodeFromString(serializer, text)
    } catch (e: SerializationException) {
        throw ApiException("Unerwartete Antwort des Servers.", 200, e)
    } catch (e: IllegalArgumentException) {
        throw ApiException("Unerwartete Antwort des Servers.", 200, e)
    }

    /** The body of a successful answer; otherwise an [ApiException] with the server's message. */
    private suspend fun send(request: Request, client: OkHttpClient = this.client): String {
        try {
            client.newCall(request).await().use { response ->
                val text = withContext(Dispatchers.IO) { response.body.string() }
                if (response.isSuccessful) return text
                throw ApiException(errorMessage(response.code, text), response.code)
            }
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            throw ApiException(
                if (e is InterruptedIOException) "Der Server antwortet nicht." else "Keine Verbindung zum Server. Bitte die Internetverbindung prüfen.",
                null, e,
            )
        }
    }

    private fun errorMessage(code: Int, body: String): String {
        runCatching { json.decodeFromString(ErrorBody.serializer(), body).error }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        return when (code) {
            // Cloudflare redirects to its login (not followed) or refuses: the service token is missing or revoked.
            in 300..399, 401, 403 -> "Zugriff verweigert. Bitte die Verbindung in den Einstellungen neu einrichten."
            404 -> "Nicht gefunden."
            in 500..599 -> "Serverfehler ($code). Bitte später erneut versuchen."
            else -> "Anfrage fehlgeschlagen ($code)."
        }
    }

    companion object {
        /**
         * The app's client: no redirects, as OkHttp would carry the service token to another host, and Cloudflare's
         * redirect to its login page is better answered as "access denied".
         */
        fun client(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

/** Runs the call asynchronously; cancelling the coroutine cancels the call. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, value, _ -> value.close() }
        }
    })
}
