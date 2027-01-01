package org.canterburyairpatrol.smm

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.Instant

class PlanningTest {
    private val server = MockWebServer()
    private val base get() = "http://127.0.0.1:${server.port}/smm"
    private val client by lazy { SmmClient.withToken(base, "device") }

    @Before fun start() = server.start()

    @After fun stop() = server.close()

    private fun reply(body: String) = server.enqueue(MockResponse.Builder().body(body).build())
    private fun redirect(path: String) = server.enqueue(MockResponse.Builder().code(302).addHeader("Location", path).build())

    @Test fun createsInspectsAndClosesMission() = runBlocking {
        server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "csrftoken=abc; Path=/").build())
        server.enqueue(MockResponse.Builder().code(302).addHeader("Set-Cookie", "sessionid=s; Path=/").build())
        val session = SmmClient.login(base, "Lee", "pass")
        server.takeRequest()
        server.takeRequest()
        redirect("/mission/42/details/")
        reply(
            """{"mission":{"id":42,"name":"Coast","creator":"Lee","started":"2026-02-01T10:00:00Z"},
            "me":"Lee","admin":true,"can_add_users":true,"can_add_organizations":true,
            "mission_users":[{"user_id":7,"user":"Lee","permissions":{"admin":true}}],
            "mission_organizations":[{"organization":{"id":8,"name":"CAP"},"permissions":{"add_user":true}}]}""",
        )
        redirect("/smm/mission/42/details/")
        val id = session.missions.create("Coast", "Air & sea")!!
        assertEquals(42L, id)
        val details = session.missions.details(id)
        assertEquals(Instant.parse("2026-02-01T10:00:00Z"), details.mission.started)
        assertTrue(details.members.single().permissions.admin)
        assertEquals("CAP", details.organizations.single().organization.name)
        session.missions.close(id)
        val create = server.takeRequest()
        assertEquals("/smm/mission/new/", create.target)
        assertEquals("mission_name=Coast&mission_description=Air+%26+sea", create.body!!.utf8())
        assertEquals("/smm/mission/42/details/", server.takeRequest().target)
        val close = server.takeRequest()
        assertEquals("POST", close.method)
        assertEquals("/smm/mission/42/close/", close.target)
        assertEquals("abc", create.headers["X-CSRFToken"])
        assertEquals(5, server.requestCount)
    }

    @Test fun readsMissionCreatedWithToken() {
        server.enqueue(
            MockResponse.Builder().code(201).addHeader("Content-Type", "application/json").body(
                """{"mission":{"id":42,"name":"Coast","description":"","started":"2026-12-30T09:41:06.507Z",
                "creator":"Lee","closed":null,"closed_by":null,"admin":true}}""",
            ).build(),
        )
        assertEquals(42L, runBlocking { client.missions.create("Coast") })
        server.enqueue(MockResponse.Builder().code(201).body("""{"mission":{"name":"Coast"}}""").build())
        assertThrows(InvalidResponseException::class.java) { runBlocking { client.missions.create("Coast") } }
    }

    @Test fun acceptsJsonAndRejectsUnconfirmedCreation() {
        reply("""{"id":"42"}""")
        assertEquals(42L, runBlocking { client.missions.create("Coast") })
        redirect("https://other.example/mission/42/details/")
        assertThrows(SmmHttpException::class.java) { runBlocking { client.missions.create("Coast") } }
        reply("<html>Form rejected</html>")
        assertThrows(InvalidResponseException::class.java) { runBlocking { client.missions.create("Coast") } }
        server.enqueue(MockResponse.Builder().code(204).build())
        assertNull(runBlocking { client.missions.create("Coast") })
    }

    @Test fun managesOnlyMissionMemberships() = runBlocking {
        redirect("/mission/42/details/")
        redirect("/mission/42/details/")
        reply("")
        redirect("/mission/42/details/")
        client.missions.addMember(42, 7)
        client.missions.addOrganization(42, 8)
        client.missions.setMemberPermission(42, 7, MissionPermission.ADMIN, false)
        client.missions.setOrganizationPermission(42, 8, MissionPermission.ADD_USER, true)
        assertEquals("user=7", server.takeRequest().body!!.utf8())
        assertEquals("organization=8", server.takeRequest().body!!.utf8())
        val member = server.takeRequest()
        assertEquals("PATCH", member.method)
        assertEquals("/smm/mission/42/users/7/", member.target)
        assertEquals("""{"admin":false}""", member.body!!.utf8())
        val org = server.takeRequest()
        assertEquals("/smm/mission/42/organizations/8/", org.target)
        assertEquals("add_user=true", org.body!!.utf8())
    }

    @Test fun tokenMissionRequestsExposeServerDenials() {
        server.enqueue(MockResponse.Builder().code(403).build())
        val denied = assertThrows(SmmHttpException::class.java) { runBlocking { client.missions.create("Coast") } }
        assertEquals(403, denied.status)
        assertEquals("Bearer device", server.takeRequest().headers["Authorization"])
        assertEquals(1, server.requestCount)
    }

    @Test fun previewsAndSavesAllPatterns() = runBlocking {
        val cases = listOf(
            Triple(SearchPlan.sector(3, 7, 20), "sector/create", "poi_id=3"),
            Triple(SearchPlan.expandingBox(3, 7, 20, 4, 90), "expandingbox/create", "poi_id=3"),
            Triple(SearchPlan.trackline(3, 7, 20), "trackline/create", "line_id=3"),
            Triple(SearchPlan.shoreline(3, 7, 20), "shoreline/create", "line_id=3"),
            Triple(SearchPlan.creepingLineTrack(3, 7, 20, 400), "creepingline/create/track", "line_id=3"),
            Triple(SearchPlan.creepingLinePolygon(3, 7, 20), "creepingline/create/polygon", "poly_id=3"),
        )
        val geometry = """{"type":"LineString","coordinates":[[172,-43],[173,-44]]}"""
        for ((plan, path, source) in cases) {
            reply("""{"features":[{"id":null,"properties":{"pk":null},"geometry":$geometry}]}""")
            reply("""{"features":[{"id":31,"properties":{"pk":"31"},"geometry":$geometry}]}""")
            val preview = client.searches.preview(plan)
            val saved = client.searches.create(plan, "key-${path.replace('/', '-')}")!!
            assertEquals(31L, saved.id)
            assertEquals(listOf(Waypoint(-43.0, 172.0), Waypoint(-44.0, 173.0)), preview.waypoints)
            assertEquals(preview.waypoints, saved.waypoints)
            val params = "$source&asset_type_id=7&sweep_width=20" + when (path) {
                "expandingbox/create" -> "&iterations=4&first_bearing=90"
                "creepingline/create/track" -> "&width=400"
                else -> ""
            }
            val get = server.takeRequest()
            assertEquals("GET", get.method)
            assertEquals("/smm/search/$path/?$params", get.target)
            val post = server.takeRequest()
            assertEquals("POST", post.method)
            assertEquals("/smm/search/$path/", post.target)
            assertEquals(params, post.body!!.utf8())
            assertEquals("key-${path.replace('/', '-')}", post.headers["Idempotency-Key"])
            assertEquals("Bearer device", post.headers["Authorization"])
        }
    }

    @Test fun managesSavedSearch() = runBlocking {
        repeat(3) { reply("Success") }
        client.searches.unqueue(31)
        client.searches.abandon(31, "Weather & fuel")
        client.searches.delete(31)
        val unqueue = server.takeRequest()
        assertEquals("DELETE", unqueue.method)
        assertEquals("/smm/search/31/queue/", unqueue.target)
        val abandon = server.takeRequest()
        assertEquals("POST", abandon.method)
        assertEquals("/smm/search/31/abandon/", abandon.target)
        assertEquals("reason=Weather+%26+fuel", abandon.body!!.utf8())
        val delete = server.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals("/smm/search/31/", delete.target)
    }

    @Test fun rejectsBadPlansAndPreservesConflicts() {
        assertThrows(IllegalArgumentException::class.java) { SearchPlan.expandingBox(1, 2, 3, 0) }
        assertThrows(IllegalArgumentException::class.java) { SearchPlan.expandingBox(1, 2, 3, 1, 361) }
        assertThrows(IllegalArgumentException::class.java) { SearchPlan.creepingLineTrack(1, 2, 3, 0) }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { client.searches.abandon(1, " ") } }
        val plan = SearchPlan.sector(1, 2, 3)
        server.enqueue(MockResponse.Builder().code(409).build())
        val error = assertThrows(SmmHttpException::class.java) { runBlocking { client.searches.create(plan, "retry") } }
        assertEquals(409, error.status)
        reply("""{"features":[{"id":null,"properties":{},"geometry":{"type":"Point","coordinates":[1,2]}}]}""")
        assertThrows(InvalidResponseException::class.java) { runBlocking { client.searches.create(plan) } }
        assertEquals(2, server.requestCount)
    }
}
