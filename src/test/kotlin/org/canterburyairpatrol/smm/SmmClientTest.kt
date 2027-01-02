package org.canterburyairpatrol.smm

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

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
        server.enqueue(
            MockResponse.Builder().code(302)
                .addHeader("Set-Cookie", "csrftoken=second; Path=/")
                .addHeader("Set-Cookie", "sessionid=abc; Path=/")
                .addHeader("Location", "/").build(),
        )
        reply("Okay")
        val session = SmmClient.login(base, "a b", "p&ss")
        session.missions.reportUserPosition(5, "a b", position)
        assertEquals("/smm/accounts/login/", server.takeRequest().url.encodedPath)
        val login = server.takeRequest()
        assertEquals("first", login.headers["X-CSRFToken"])
        assertEquals("username=a+b&password=p%26ss", login.body!!.utf8())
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
        val asset = client.assets.list().single()
        assertEquals("Aircraft", client.assets.get(asset.id).assetType)
        val context = client.assets.mission(asset.id)
        assertNull(context.lastCommand)
        assertNull(context.currentSearchId)
        assertEquals(context.missionId, client.missions.active().single().id)
        for (path in listOf("assets/", "assets/7/", "assets/7/mission/", "mission/list/?only=active")) {
            val request = server.takeRequest()
            assertEquals("/smm/$path", request.target)
            assertEquals("application/json", request.headers["Accept"])
        }
    }

    @Test fun positionHandlesCommandsAndUnassignedAssets() = runBlocking {
        reply("Continue")
        reply("""{"action":"G","latitude":-43.3,"longitude":171.5}""")
        assertEquals(PositionReport(recorded = false, command = null), client.assets.reportPosition(42, position))
        val report = server.takeRequest()
        assertEquals("/smm/data/assets/42/position/add/", report.url.encodedPath)
        assertEquals("lat=-43.5&lon=172.6&alt=35.5&heading=270&fix=3", report.body!!.utf8())
        assertEquals(-43.3, client.assets.reportPosition(42, position).command!!.latitude)
        server.takeRequest()
        reply("{}")
        val stored = client.assets.reportPosition(42, Position(-43.5, 172.6, heading = 0))
        assertEquals(PositionReport(recorded = true, command = null), stored)
        assertEquals("lat=-43.5&lon=172.6&heading=0", server.takeRequest().body!!.utf8())
    }

    @Test fun savesRestoresAndEndsSession() {
        server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "csrftoken=first; Path=/").build())
        server.enqueue(
            MockResponse.Builder().code(302).addHeader("Set-Cookie", "csrftoken=second; Path=/")
                .addHeader("Set-Cookie", "sessionid=abc; Path=/").build(),
        )
        val saved = runBlocking { SmmClient.login(base, "a", "b") }.use { it.session!! }
        assertEquals("abc" to "second", saved.id to saved.csrfToken)
        assertFalse("abc" in saved.toString())
        repeat(2) { server.takeRequest() }

        val restored = SmmClient.withSession(base, saved)
        server.enqueue(MockResponse.Builder().code(500).build())
        assertThrows(SmmHttpException::class.java) { runBlocking { restored.logout() } }
        assertNotNull(restored.session)
        server.takeRequest()
        reply("<html>Logged out</html>")
        runBlocking { restored.logout() }
        val logout = server.takeRequest()
        assertEquals("POST", logout.method)
        assertEquals("/smm/accounts/logout/", logout.target)
        assertEquals("second", logout.headers["X-CSRFToken"])
        assertEquals(setOf("sessionid=abc", "csrftoken=second"), logout.headers["Cookie"]!!.split("; ").toSet())
        assertNull(restored.session)

        assertNull(client.session)
        assertThrows(IllegalStateException::class.java) { runBlocking { client.logout() } }
        for (value in listOf("", "a;b", "a\r\nb")) {
            assertThrows(IllegalArgumentException::class.java) { SmmSession(value, "csrf") }
        }
    }

    @Test fun retriesOnlyReadsOnConnectionsClosedByServer() {
        fun replyThenHangUp() =
            server.enqueue(MockResponse.Builder().body("""{"assets":[]}""").onResponseEnd(SocketEffect.ShutdownConnection).build())
        replyThenHangUp()
        runBlocking { client.assets.list() }
        Thread.sleep(200)
        replyThenHangUp()
        runBlocking { client.assets.list() }
        assertEquals(2, server.requestCount)
        Thread.sleep(200)
        reply("Okay")
        assertThrows(IOException::class.java) { runBlocking { client.assets.setStatus(7, 3, "") } }
        assertEquals(2, server.requestCount)
    }

    @Test fun rejectsImpossiblePositions() {
        for ((message, build) in listOf<Pair<String, () -> Position>>(
            "Invalid latitude or longitude" to { Position(91.0, 0.0) },
            "Altitude must be a finite number" to { Position(0.0, 0.0, altitude = Double.NaN) },
            "Heading must be between 0 and 360 degrees" to { Position(0.0, 0.0, heading = -1) },
            "Heading must be between 0 and 360 degrees" to { Position(0.0, 0.0, heading = 361) },
        )) {
            assertEquals(message, assertThrows(IllegalArgumentException::class.java) { build() }.message)
        }
        assertEquals(360, Position(0.0, 0.0, heading = 360).heading)
    }

    @Test fun closeReleasesOnlyItsOwnHttpClient() {
        reply("""{"assets":[]}""")
        runBlocking { client.assets.list() }
        client.close()
        assertThrows(IOException::class.java) { runBlocking { client.assets.list() } }

        val shared = OkHttpClient.Builder().readTimeout(Duration.ofMillis(200)).build()
        val borrower = SmmClient.withToken(base, "secret", shared)
        borrower.close()
        assertFalse(shared.dispatcher.executorService.isShutdown)
        // Nothing is enqueued, so the caller's read timeout applies.
        assertThrows(SocketTimeoutException::class.java) { runBlocking { borrower.tokenInfo() } }
        shared.dispatcher.executorService.shutdown()
    }

    @Test fun closeLetsQueuedCallsFinish() = runBlocking {
        // OkHttp runs five calls to a host at once and queues the rest.
        repeat(8) {
            server.enqueue(MockResponse.Builder().body("""{"assets":[]}""").headersDelay(300, TimeUnit.MILLISECONDS).build())
        }
        val calls = List(8) { client.assets.listAsync() }
        repeat(5) { server.takeRequest() }
        client.close()
        for (call in calls) assertTrue(call.get(5, TimeUnit.SECONDS).isEmpty())
        val error = assertThrows(IOException::class.java) { runBlocking { client.assets.list() } }
        assertEquals("The SMM client is closed", error.message)
    }

    @Test fun ignoresRedirectAndCookieSettingsOfSuppliedClient() {
        val jar = object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = fail("Shared cookies")
            override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder().domain("127.0.0.1").name("a").value("b").build())
        }
        val shared = OkHttpClient.Builder().followRedirects(true).cookieJar(jar).build()
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/x/").addHeader("Set-Cookie", "c=d").build())
        SmmClient.withToken(base, "secret", shared).use {
            assertThrows(SmmHttpException::class.java) { runBlocking { it.tokenInfo() } }
        }
        assertNull(server.takeRequest().headers["Cookie"])
        assertEquals(1, server.requestCount)
        shared.dispatcher.executorService.shutdown()
    }

    @Test fun readsResponsesOffTheCallersThread() = runBlocking {
        assertNotEquals(Thread.currentThread(), request { Thread.currentThread() })
    }

    @Test fun rejectsInsecureRemoteUrl() {
        for (host in listOf("example.org", "localhost.example.org", "10.0.2.3", "192.168.1.5")) {
            assertThrows(IllegalArgumentException::class.java) { SmmClient.withToken("http://$host", "secret") }
        }
        for (host in listOf("localhost:8000", "127.0.0.1", "[::1]:8000", "10.0.2.2:8000")) {
            SmmClient.withToken("http://$host", "secret").close()
        }
    }

    private fun feature(type: String, coordinates: String) = """
        {"features":[{"id":31,"properties":{"name":"Coast"},
          "geometry":{"type":"$type","coordinates":$coordinates}}]}
    """

    @Test fun searchLifecycle() = runBlocking {
        reply("""{"object_url":"$base/search/31/?source=queue","distance":15,"length":900,"sweep_width":42}""")
        reply("Success")
        reply("Success")
        val line = feature("LineString", "[[172,-43,300],[173,-44]]")
        reply(line)
        reply(line)
        reply("Completed")
        val offer = client.searches.next(7, -43.0, 172.0)!!
        assertEquals(SearchOffer(31, 15, 900, 42), offer)
        client.searches.queue(offer.id)
        client.searches.queue(offer.id, 7)
        val data = client.searches.begin(offer.id, 7)!!
        assertEquals("Coast", data.properties["name"])
        assertEquals(listOf(Waypoint(-43.0, 172.0), Waypoint(-44.0, 173.0)), data.waypoints)
        assertEquals(data, client.searches.get(31))
        client.searches.finish(31, 7)

        fun checkPost(path: String, body: String) {
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/smm/search/$path/", request.target)
            assertEquals(body, request.body?.utf8().orEmpty())
        }
        checkPost("find/closest", "asset_id=7&latitude=-43.0&longitude=172.0")
        checkPost("31/queue", "")
        checkPost("31/queue", "asset=7")
        checkPost("31/begin", "asset_id=7")
        assertEquals("/smm/search/31/", server.takeRequest().target)
        checkPost("31/finished", "asset_id=7")
    }

    @Test fun emptySearchResults() = runBlocking {
        for (code in listOf(404, 204)) {
            server.enqueue(MockResponse.Builder().code(code).build())
            assertNull(client.searches.next(7, 0.0, 0.0))
        }
        reply("""{"object_url":"/"}""")
        assertNull(client.searches.next(7, 0.0, 0.0))
        reply("Unavailable")
        assertNull(client.searches.begin(31, 7))
        server.enqueue(MockResponse.Builder().code(204).build())
        assertNull(client.searches.begin(31, 7))
        reply("""{"features":[]}""")
        assertNull(client.searches.get(31))
    }

    @Test fun rejectsInvalidOffersAndSurfacesDeniedSearch() {
        for (url in listOf("/search/0/", "https://other.example/search/31/", "/assets/31/", "/search/31/../")) {
            reply("""{"object_url":"$url"}""")
            assertThrows(InvalidResponseException::class.java) { runBlocking { client.searches.next(7, 0.0, 0.0) } }
        }
        server.enqueue(MockResponse.Builder().code(403).build())
        val error = assertThrows(SmmHttpException::class.java) { runBlocking { client.searches.begin(31, 7) } }
        assertEquals(403, error.status)
    }

    @Test fun preservesNestedGeometryAndRejectsMalformedCoordinates() {
        val point = parseSearch(feature("Point", "[172,-43.5,300]"), 31)!!
        assertEquals(listOf(172.0, -43.5, 300.0), point.rawGeometry["coordinates"])
        val ring = "[[1,2],[2,3],[3,4],[1.0,2]]"
        val polygon = parseSearch(feature("MultiPolygon", "[[$ring],[$ring]]"), 31)!!
        assertEquals(8, polygon.waypoints.size)
        assertEquals(2, (polygon.rawGeometry["coordinates"] as List<*>).size)
        for (body in listOf(
            feature("Point", "[181,0]"), feature("Point", "[true,0]"),
            feature("LineString", "[[0,0]]"), feature("Polygon", "[[[1,2],[2,3],[3,4],[4,5]]]"),
            feature("MultiPoint", "[[1,2],[3,91]]"), feature("Unknown", "[1,2]"),
        )) {
            assertThrows(InvalidResponseException::class.java) { parseSearch(body, 31) }
        }
    }

    @Test fun readsAndUpdatesGlobalAssetStatus() = runBlocking {
        reply("""{"values":[{"id":3,"name":"Available","description":"Ready","inop":false}]}""")
        reply("{}")
        reply("Okay")
        reply("""{"status":"Available","inop":false,"since":"2026-02-01T10:00:00Z","notes":"Ready & waiting"}""")
        val value = client.assets.statusValues().single()
        assertEquals("/smm/assets/status/values/", server.takeRequest().target)
        assertNull(client.assets.status(7))
        assertEquals("/smm/assets/7/status/", server.takeRequest().target)
        client.assets.setStatus(7, value.id, "Ready & waiting")
        val update = server.takeRequest()
        assertEquals("/smm/assets/7/status/", update.target)
        assertEquals("value_id=3&notes=Ready+%26+waiting", update.body!!.utf8())
        assertEquals(AssetStatus("Available", false, Instant.parse("2026-02-01T10:00:00Z"), "Ready & waiting"), client.assets.status(7))
    }

    @Test fun readsCommandAndResponseWithoutReportingPosition() = runBlocking {
        reply(
            """{"command":{"id":2,"issued_by":"Sam","action_txt":"Return","latitude":-43,"longitude":172,
            "response":{"by":"Alex","type":"ACK","message":"Returning"}}}""",
        )
        val command = client.assets.command(7)!!
        assertEquals("/smm/assets/7/command/", server.takeRequest().target)
        assertEquals("Return", command.actionText)
        assertEquals("Sam", command.issuedBy)
        assertEquals("Returning", command.response?.message)
        assertEquals("", command.action)
        reply("{}")
        reply("""{"command":{}}""")
        assertNull(client.assets.command(7))
        assertNull(client.assets.command(7))
    }

    @Test fun readsTimestampsWithOffsets() {
        val noon = Instant.parse("2026-02-01T12:00:00Z")
        for (expires in listOf("2026-02-01T12:00:00+00:00", "2026-02-02T01:00:00+13:00", "2026-02-01T12:00:00Z")) {
            reply("""{"scope_type":"asset","expires":"$expires"}""")
            assertEquals(noon, runBlocking { client.tokenInfo() }.expires)
        }
        reply("""{"scope_type":"asset","expires":"tomorrow"}""")
        assertThrows(InvalidResponseException::class.java) { runBlocking { client.tokenInfo() } }
    }

    @Test fun rejectsIncompleteStatusAndCommand() {
        reply("""{"status":"Available"}""")
        assertThrows(InvalidResponseException::class.java) { runBlocking { client.assets.status(7) } }
        reply("""{"command":{"action":"G","latitude":91,"longitude":0}}""")
        assertThrows(InvalidResponseException::class.java) { runBlocking { client.assets.command(7) } }
    }

    @Test fun rejectsAbsentFieldsAndEmptyResponses() {
        val calls = listOf<Pair<String, suspend () -> Any?>>(
            """{"assets":[{"id":1}]}""" to { client.assets.list() },
            """{"assets":[{"id":1,"name":null,"type_id":1,"type_name":"Plane","owner":"CAP"}]}""" to { client.assets.list() },
            """{"missions":[{"id":2,"name":"SAR"}]}""" to { client.missions.list() },
            "{}" to { client.missions.list() },
            "null" to { client.assets.get(1) },
            "<html>" to { client.assets.get(1) },
            "" to { client.assets.get(1) },
        )
        for ((body, call) in calls) {
            reply(body)
            assertThrows(body, InvalidResponseException::class.java) { runBlocking { call() } }
        }
        server.enqueue(MockResponse.Builder().code(204).build())
        assertThrows(InvalidResponseException::class.java) { runBlocking { client.assets.get(1) } }
        server.enqueue(MockResponse.Builder().code(204).build())
        assertThrows(InvalidResponseException::class.java) { runBlocking { client.assets.reportPosition(7, position) } }
    }

    @Test fun keepsReadableMissionsAndAssets() = runBlocking {
        reply("""{"missions":[{"id":1,"name":"A","creator":null},{"id":2,"name":"B","creator":"Lee"}]}""")
        val missions = client.missions.list()
        assertEquals(listOf(2L), missions.map { it.id })
        assertEquals(0, missions.rejected.single().index)
        assertTrue(missions.rejected.single().reason.isNotBlank())
        reply("""{"assets":[{"id":7,"name":"Plane","type_id":1,"type_name":"Aircraft","owner":"CAP"},{"id":8}]}""")
        val assets = client.assets.list()
        assertEquals(7L, assets.single().id)
        assertEquals(1, assets.rejected.single().index)
        reply("""{"assets":[{"id":7,"name":"Plane"},"?"]}""")
        assertEquals(1, client.missions.assets(5).rejected.single().index)
    }

    @Test fun listsMissionsAndAssignmentStatuses() = runBlocking {
        reply("""{"asset_types":[{"id":1,"name":"Plane"}]}""")
        reply("""{"missions":[]}""")
        reply("""{"missions":[]}""")
        reply("""{"assets":[{"id":7,"name":"A","status":{"status":"Searching","since":"2026-02-01T11:00:00Z"}}]}""")
        reply("""{"values":[{"id":8,"name":"Searching"}]}""")
        assertEquals("Plane", client.assets.types().single().name)
        assertTrue(client.missions.list().isEmpty())
        assertTrue(client.missions.list(MissionFilter.CLOSED).isEmpty())
        val assignment = client.missions.assets(5, includeRemoved = true).single()
        assertEquals(client.missions.assetStatusValues().single().name, assignment.status?.status)
        for (path in listOf(
            "assets/assettypes/", "mission/list/?only=all", "mission/list/?only=closed",
            "mission/5/assets/?include_removed=true", "mission/asset/status/values/",
        )) {
            assertEquals("/smm/$path", server.takeRequest().target)
        }
    }

    @Test fun managesAssignmentsWithoutFollowingRedirects() = runBlocking {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/mission/5/details/").build())
        reply("Okay")
        reply("Okay")
        client.missions.addAsset(5, 7)
        client.missions.setAssetStatus(5, 7, 8, "Ready")
        client.missions.commandAsset(5, 7, "G", "Investigate", Waypoint(-43.0, 172.0))
        val add = server.takeRequest()
        assertEquals("/smm/mission/5/assets/", add.target)
        assertEquals("asset=7", add.body!!.utf8())
        val status = server.takeRequest()
        assertEquals("/smm/mission/5/assets/7/status/", status.target)
        assertEquals("value_id=8&notes=Ready", status.body!!.utf8())
        val command = server.takeRequest()
        assertEquals("/smm/mission/5/assets/command/set/", command.target)
        assertEquals("asset=7&command=G&reason=Investigate&latitude=-43.0&longitude=172.0", command.body!!.utf8())
    }

    @Test fun assignmentLoginRedirectIsAnError() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/accounts/login/").build())
        val error = assertThrows(SmmHttpException::class.java) { runBlocking { client.missions.addAsset(5, 7) } }
        assertEquals(302, error.status)
        assertTrue(error is SessionExpiredException)
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/smm/accounts/login/?next=/x/").build())
        assertThrows(SessionExpiredException::class.java) { runBlocking { client.assets.list() } }
    }

    @Test fun explainsServerErrors() {
        fun failure(body: String, type: String): SmmHttpException {
            server.enqueue(MockResponse.Builder().code(403).addHeader("Content-Type", type).body(body).build())
            return assertThrows(SmmHttpException::class.java) { runBlocking { client.searches.begin(31, 7) } }
        }
        val text = failure("Search already completed", "text/html; charset=utf-8")
        assertEquals("Search already completed", text.reason)
        assertEquals("SMM returned HTTP 403: Search already completed", text.message)
        val coded = failure("""{"code":"forbidden","message":"Access denied.","error":"Access denied."}""", "application/json")
        assertEquals("forbidden", coded.code)
        assertEquals("Access denied.", coded.reason)
        val form = failure(
            """{"errors":{"reason":["This field is required."]},"code":"bad_request","message":"Check the request fields."}""",
            "application/json",
        )
        assertEquals(mapOf("reason" to listOf("This field is required.")), form.errors)
        assertEquals("SMM returned HTTP 403: This field is required.", form.message)
        for (body in listOf("<!doctype html><h1>Forbidden</h1>", "")) {
            val page = failure(body, "text/html")
            assertNull(page.reason)
            assertEquals("SMM returned HTTP 403", page.message)
        }
    }

    @Test fun removalUsesSessionCsrf() = runBlocking {
        server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "csrftoken=a; Path=/").build())
        server.enqueue(MockResponse.Builder().code(302).addHeader("Set-Cookie", "sessionid=b; Path=/").build())
        reply("")
        val session = SmmClient.login(base, "user", "pass")
        session.missions.removeAsset(5, 7)
        server.takeRequest()
        server.takeRequest()
        val removal = server.takeRequest()
        assertEquals("DELETE", removal.method)
        assertEquals("/smm/mission/5/assets/7/", removal.target)
        assertEquals("a", removal.headers["X-CSRFToken"])
    }

    @Test fun commandOptionsAndReplyUseServerCodesAndCommandId() = runBlocking {
        reply(
            """{"assets":[{"id":7,"name":"Aircraft"}],"commands":[{"value":"GOTO","label":"Goto position"}],
            "requires_position":["GOTO"]}""",
        )
        val options = client.missions.commandOptions(5)
        assertEquals("/smm/mission/5/assets/command/set/", server.takeRequest().target)
        assertEquals(options.commands.single().value, options.requiresPosition.single())
        reply("""{"command":{"id":11,"action":"GOTO","response":{"set":null}}}""")
        val current = client.assets.command(options.assets.single().id)!!
        assertFalse(current.hasResponse)
        server.takeRequest()
        reply("""{"command":{"id":11,"action":"GOTO","response":{"set":"2026-02-01T12:00:00Z","type":"ACK","by":"Lee"}}}""")
        val result = client.assets.respondToCommand(7, current.id!!, "ACK", "Received & understood")!!
        assertTrue(result.hasResponse)
        assertEquals("Lee", result.response?.by)
        val post = server.takeRequest()
        assertEquals("POST", post.method)
        assertEquals("/smm/assets/7/command/", post.target)
        assertEquals("command_id=11&type=ACK&message=Received+%26+understood", post.body!!.utf8())
        assertEquals("Bearer secret", post.headers["Authorization"])
        reply("""{"command":{"id":12,"action":"RTL"}}""")
        val newer = client.assets.respondToCommand(7, 11, "ACK")!!
        assertEquals(12L, newer.id)
        assertFalse(newer.hasResponse)
    }

    @Test fun readsAssignmentStatusAndDistinguishesPermissionFailure() {
        reply("""{"status":{"status":"Searching","status_description":"On task","since":"2026-02-01T11:00:00Z","notes":null}}""")
        val status = runBlocking { client.missions.assetStatus(5, 7) }
        assertEquals(MissionAssetStatus("Searching", "On task", Instant.parse("2026-02-01T11:00:00Z"), null), status)
        assertEquals("/smm/mission/5/assets/7/status/", server.takeRequest().target)
        server.enqueue(MockResponse.Builder().code(404).body("""{"code":"not_found"}""").build())
        assertNull(runBlocking { client.missions.assetStatus(5, 7) })
        server.enqueue(MockResponse.Builder().code(403).build())
        val error = assertThrows(SmmHttpException::class.java) { runBlocking { client.missions.assetStatus(5, 7) } }
        assertEquals(403, error.status)
        reply("""{"status":{}}""")
        assertThrows(InvalidResponseException::class.java) { runBlocking { client.missions.assetStatus(5, 7) } }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { client.assets.respondToCommand(7, 11, "too-long-for-smm") }
        }
    }
}
