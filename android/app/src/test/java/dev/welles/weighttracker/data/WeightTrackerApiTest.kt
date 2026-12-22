package dev.welles.weighttracker.data

import java.time.LocalDate
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WeightTrackerApiTest {
    private val server = MockWebServer()
    private lateinit var api: WeightTrackerApi

    @Before
    fun setUp() {
        server.start()
        val config = ServerConfig(server.url("/").toString(), "client-id", "client-secret")
        api = WeightTrackerApi(WeightTrackerApi.client()) { config }
    }

    @After
    fun tearDown() = server.close()

    private fun fail(block: suspend () -> Unit): ApiException =
        assertThrows(ApiException::class.java) { runBlocking { block() } }

    @Test
    fun sendsTheServiceTokenAndReadsMeta() = runTest {
        server.enqueue(
            MockResponse(body = """{"version":"1.0","commit":"abc","app":{"versionCode":7,"versionName":"abc1234","size":10,"sha256":"ff"},"ai":true,"extra":1}"""),
        )
        val meta = api.meta()
        assertEquals(7, meta.app?.versionCode)
        assertEquals("ff", meta.app?.sha256)
        assertTrue(meta.ai)

        val request = server.takeRequest()
        assertEquals("/api/v1/meta", request.url.encodedPath)
        assertEquals("client-id", request.headers["CF-Access-Client-Id"])
        assertEquals("client-secret", request.headers["CF-Access-Client-Secret"])
    }

    @Test
    fun readsNullsOfTheServer() = runTest {
        server.enqueue(MockResponse(body = """{"version":"1.0","commit":null,"app":null,"ai":false}"""))
        assertNull(api.meta().app)
        server.enqueue(MockResponse(body = """{"dailyCalorieGoal":2000,"targetWeightKg":null}"""))
        assertEquals(Settings(2000, null), api.settings())
    }

    @Test
    fun readsADayWithDatesAndScores() = runTest {
        server.enqueue(
            MockResponse(
                body = """{"date":"2026-12-08","meals":[
                    {"id":1,"date":"2026-12-08","title":"Müsli","calories":420,"healthScore":4,"healthReason":"Ballaststoffe"},
                    {"id":2,"date":"2026-12-08","title":"Pizza","calories":1100,"healthScore":null,"healthReason":null}],
                    "totalCalories":1520,"averageScore":4.0,"goal":1400,"exceeded":true,"weightKg":81}""",
            ),
        )
        val day = api.day(LocalDate.of(2026, 12, 8))
        assertEquals(LocalDate.of(2026, 12, 8), day.meals[0].date)
        assertEquals(4, day.meals[0].healthScore)
        assertNull(day.meals[1].healthScore)
        assertTrue(day.exceeded)
        assertEquals(81, day.weightKg)
        assertEquals("/api/v1/days/2026-12-08", server.takeRequest().url.encodedPath)
    }

    @Test
    fun sendsDatesAsLocalDays() = runTest {
        server.enqueue(MockResponse(body = """{"from":"2026-11-09","to":"2026-12-08","points":[{"date":"2026-12-01","kg":80,"trend":80.5}]}"""))
        val stats = api.weightStats(30, LocalDate.of(2026, 12, 8))
        assertEquals(80.5, stats.points.single().trend, 0.0)
        val url = server.takeRequest().url
        assertEquals("/api/v1/weights/stats", url.encodedPath)
        assertEquals("30", url.queryParameter("days"))
        assertEquals("2026-12-08", url.queryParameter("to"))
    }

    @Test
    fun putsTheWeightOfADayAndReportsTheChange() = runTest {
        val change = async(start = CoroutineStart.UNDISPATCHED) { api.changes.first() }
        server.enqueue(MockResponse(body = """{"date":"2026-12-07","kg":82}"""))
        assertEquals(82, api.setWeight(LocalDate.of(2026, 12, 7), 82).kg)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/weights/2026-12-07", request.url.encodedPath)
        assertEquals("""{"kg":82}""", request.body!!.utf8())
        assertEquals(Change.Weights, change.await())
    }

    @Test
    fun postsAMealWithoutNullFields() = runTest {
        server.enqueue(MockResponse(code = 201, body = """{"id":5,"date":"2026-12-08","title":"Apfel","calories":80,"healthScore":null,"healthReason":null}"""))
        val meal = api.addMeal(MealInput(LocalDate.of(2026, 12, 8), "Apfel", 80))
        assertEquals(5, meal.id)
        val body = server.takeRequest().body!!.utf8()
        assertEquals("""{"date":"2026-12-08","title":"Apfel","calories":80,"quantity":1.0}""", body)
    }

    @Test
    fun deletingSomethingGoneIsNoError() = runTest {
        server.enqueue(MockResponse(code = 204))
        assertTrue(api.deleteMeal(3))
        server.enqueue(MockResponse(code = 404))
        assertFalse(api.deleteWeight(LocalDate.of(2026, 12, 8)))
        assertEquals("DELETE", server.takeRequest().method)
    }

    @Test
    fun estimatesWithAPreviousProposal() = runTest {
        server.enqueue(
            MockResponse(
                body = """{"questions":[],"items":[{"title":"Brot","calories":350,"healthScore":4,"healthReason":"Vollkorn","basis":"2 Scheiben","quantity":2,"unit":null},""" +
                    """{"title":"Kaffee","calories":5,"healthScore":4,"healthReason":"","basis":"","quantity":0.25,"unit":"l"}]}""",
            ),
        )
        val previous = Estimate(listOf("Wie viel Butter?"), listOf(EstimateItem("Brot", 300, 4, "Vollkorn")))
        val estimate = api.estimate(
            EstimateRequest("Brot", listOf(EstimateImage("AAAA")), listOf(QuestionAnswer("Wie viel Butter?", "viel")), previous, removed = listOf("Saft")),
        )
        assertEquals(listOf(350, 5), estimate.items.map { it.calories })
        assertEquals(0.25 to "l", estimate.items[1].quantity to estimate.items[1].unit)
        val body = server.takeRequest().body!!.utf8()
        assertTrue(body, body.contains(""""images":[{"data":"AAAA"}]"""))
        assertTrue(body, body.contains(""""answers":[{"question":"Wie viel Butter?","answer":"viel"}]"""))
        assertTrue(body, body.contains(""""previous":{"questions":["Wie viel Butter?"],"items":[{"title":"Brot","calories":300"""))
        assertTrue(body, body.contains(""""removed":["Saft"]"""))
        assertFalse(body, body.contains("correction"))
    }

    @Test
    fun postsTheDishesOfAProposalTogether() = runTest {
        server.enqueue(
            MockResponse(
                body = """[{"id":5,"date":"2026-12-08","title":"Käsebrot","calories":280},{"id":6,"date":"2026-12-08","title":"Kaffee","calories":5,"quantity":0.25,"unit":"l"}]""",
            ),
        )
        val change = async(start = CoroutineStart.UNDISPATCHED) { api.changes.first() }
        val meals = api.addMeals(
            listOf(MealInput(LocalDate.of(2026, 12, 8), "Käsebrot", 280), MealInput(LocalDate.of(2026, 12, 8), "Kaffee", 5, quantity = 0.25, unit = "l")),
        )
        assertEquals(listOf(5, 6), meals.map { it.id })
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/meals/batch", request.url.encodedPath)
        assertEquals(
            """[{"date":"2026-12-08","title":"Käsebrot","calories":280,"quantity":1.0},{"date":"2026-12-08","title":"Kaffee","calories":5,"quantity":0.25,"unit":"l"}]""",
            request.body!!.utf8(),
        )
        assertEquals(Change.Meals, change.await())
    }

    @Test
    fun showsTheServersMessage() = runTest {
        server.enqueue(MockResponse(code = 400, body = """{"error":"Das Gewicht muss zwischen 20 und 400 kg liegen."}"""))
        val error = fail { api.setWeight(LocalDate.of(2026, 12, 8), 5) }
        assertEquals(400, error.status)
        assertEquals("Das Gewicht muss zwischen 20 und 400 kg liegen.", error.message)
        assertFalse(error.offline)

        server.enqueue(MockResponse(code = 502, body = """{"error":"Die KI ist gerade nicht erreichbar."}"""))
        assertEquals("Die KI ist gerade nicht erreichbar.", fail { api.estimate(EstimateRequest("x")) }.message)
    }

    @Test
    fun cloudflareLoginIsAccessDenied() = runTest {
        // Without a valid token Cloudflare redirects to its login page; the redirect is not followed.
        server.enqueue(MockResponse(code = 302, headers = okhttp3.Headers.headersOf("Location", "https://example.cloudflareaccess.com/login")))
        val error = fail { api.meta() }
        assertEquals(302, error.status)
        assertTrue(error.message!!.startsWith("Zugriff verweigert"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun anUnreadableAnswerIsAnError() = runTest {
        server.enqueue(MockResponse(body = "<html>Bad gateway</html>"))
        assertEquals("Unerwartete Antwort des Servers.", fail { api.settings() }.message)
        server.enqueue(MockResponse(body = """{"date":"2026-13-45","meals":[],"totalCalories":0,"goal":2000,"exceeded":false}"""))
        assertEquals("Unerwartete Antwort des Servers.", fail { api.day(LocalDate.of(2026, 12, 8)) }.message)
        server.enqueue(MockResponse(code = 503, body = "<html>down</html>"))
        assertTrue(fail { api.settings() }.message!!.startsWith("Serverfehler (503)"))
    }

    @Test
    fun offlineIsAnErrorWithoutStatus() {
        val url = server.url("/").toString()
        server.close()
        val offline = WeightTrackerApi(WeightTrackerApi.client()) { ServerConfig(url) }
        val error = fail { offline.meta() }
        assertTrue(error.offline)
        assertTrue(error.message!!.startsWith("Keine Verbindung"))
    }

    @Test
    fun withoutSetupThereIsNoServer() {
        val none = WeightTrackerApi(WeightTrackerApi.client()) { null }
        assertEquals("Kein Server eingerichtet.", fail { none.meta() }.message)
    }
}
