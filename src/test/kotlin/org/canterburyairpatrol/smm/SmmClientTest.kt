package org.canterburyairpatrol.smm

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class SmmClientTest {
    private val server = MockWebServer()
    private val position = Position(-43.5, 172.6, 35.5, 270, 3)
    private val base get() = server.url("/smm").newBuilder().host("127.0.0.1").build().toString()
    private val client by lazy { SmmClient.withToken(base, "secret") }

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun reply(body: String) = server.enqueue(MockResponse.Builder().body(body).build())

    @Test fun sessionRotatesCsrfAndEncodesUsername() = runBlocking {
        server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "csrftoken=first; Path=/").build())
        server.enqueue(MockResponse.Builder().code(302)
            .addHeader("Set-Cookie", "csrftoken=second; Path=/")
            .addHeader("Set-Cookie", "sessionid=abc; Path=/")
            .addHeader("Location", "/").build())
        reply("Okay")
        val session = SmmClient.login(base, "a b", "p&ss")
        session.reportUserPosition(5, "a b", position)
        assertEquals("/smm/accounts/login/", server.takeRequest().url.encodedPath)
        val login = server.takeRequest()
        assertEquals("first", login.headers["X-CSRFToken"])
        assertEquals("login=a+b&password=p%26ss", login.body!!.utf8())
        val report = server.takeRequest()
        assertEquals("/smm/mission/5/data/user/a%20b/position/add/", report.url.encodedPath)
        assertEquals("second", report.headers["X-CSRFToken"])
        assertTrue(report.headers["Cookie"]!!.contains("sessionid=abc"))
        assertNull(report.headers["Authorization"])
    }

    @Test fun rejectsLoginFormAndRedirectWithoutSession() {
        for (status in listOf(200, 302)) {
            server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "csrftoken=a; Path=/").build())
            server.enqueue(MockResponse.Builder().code(status).build())
            assertThrows(LoginException::class.java) { runBlocking { SmmClient.login(base, "a", "b") } }
        }
    }

    @Test fun tokenDoesNotFollowRedirects() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/login").build())
        reply("{}")
        val error = assertThrows(SmmHttpException::class.java) { runBlocking { client.tokenInfo() } }
        assertEquals(302, error.status)
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("/smm/tokens/current/", request.url.encodedPath)
        assertEquals("Bearer secret", request.headers["Authorization"])
    }

    @Test fun readsSeparateAssetAndMissionEndpoints() = runBlocking {
        reply("""{"assets":[{"id":7,"name":"Plane","type_id":1,"type_name":"Aircraft","owner":"CAP"}]}""")
        reply("""{"asset_id":7,"name":"Plane","asset_type":"Aircraft","owner":"CAP"}""")
        reply("""{"mission_id":2,"last_command":{}}""")
        reply("""{"missions":[{"id":2,"name":"SAR","creator":"User"}]}""")
        val asset = client.assets().single()
        assertEquals("Aircraft", client.asset(asset.id).assetType)
        val context = client.assetMission(asset.id)
        assertNull(context.lastCommand)
        assertNull(context.currentSearchId)
        assertEquals(context.missionId, client.activeMissions().single().id)
        for (path in listOf("assets/", "assets/7/", "assets/7/mission/", "mission/list/?only=active")) {
            val request = server.takeRequest()
            assertEquals("/smm/$path", request.target)
            assertEquals("application/json", request.headers["Accept"])
        }
    }

    @Test fun positionHandlesCommandsAndUnassignedAssets() = runBlocking {
        reply("Continue")
        reply("""{"action":"G","latitude":-43.3,"longitude":171.5}""")
        assertNull(client.reportAssetPosition(42, position))
        val report = server.takeRequest()
        assertEquals("/smm/data/assets/42/position/add/", report.url.encodedPath)
        assertEquals("lat=-43.5&lon=172.6&alt=35.5&heading=270&fix=3", report.body!!.utf8())
        assertEquals(-43.3, client.reportAssetPosition(42, position)!!.latitude)
    }

    @Test fun rejectsInsecureRemoteUrl() {
        assertThrows(IllegalArgumentException::class.java) { SmmClient.withToken("http://example.org", "secret") }
    }
}
