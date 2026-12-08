package dev.welles.weighttracker.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerConfigTest {
    @Test
    fun readsTheSetupJsonOfTheWebApp() {
        val config = ServerConfig.parseSetupJson("""  {"url":"https://weight.welles.app/","clientId":" id.access ","clientSecret":"s3cret","more":1} """)!!
        assertEquals("https://weight.welles.app", config.url)
        assertEquals("id.access", config.clientId)
        assertEquals("weight.welles.app", config.host)
        assertEquals(mapOf("CF-Access-Client-Id" to "id.access", "CF-Access-Client-Secret" to "s3cret"), config.accessHeaders())
    }

    @Test
    fun aLocalServerNeedsNoToken() {
        val config = ServerConfig.parseSetupJson("""{"url":"http://10.0.2.2:5090"}""")!!
        assertTrue(config.accessHeaders().isEmpty())
        assertFalse(config.isHttps)
        assertTrue(ServerConfig("https://weight.welles.app").isHttps)
    }

    @Test
    fun refusesWhatIsNoSetup() {
        assertNull(ServerConfig.parseSetupJson("https://weight.welles.app"))
        assertNull(ServerConfig.parseSetupJson("""{"clientId":"a","clientSecret":"b"}"""))
        assertNull(ServerConfig.parseSetupJson("""{"url":"ftp://weight.welles.app"}"""))
        assertNull(ServerConfig.parseSetupJson("""{"url":"weight.welles.app"}"""))
        assertNull(ServerConfig.parseSetupJson(""))
    }

    @Test
    fun neverPrintsTheSecret() {
        assertFalse(ServerConfig("https://x", "id", "s3cret").toString().contains("s3cret"))
    }
}
