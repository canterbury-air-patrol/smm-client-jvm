package org.canterburyairpatrol.smm

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class PlanningTest {
    private val server = MockWebServer()
    private val base get() = "http://127.0.0.1:${server.port}/smm"
    private val client by lazy { SmmClient.withToken(base, "device") }

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun reply(body: String) = server.enqueue(MockResponse.Builder().body(body).build())
    private fun redirect(path: String) = server.enqueue(MockResponse.Builder().code(302).addHeader("Location", path).build())

    @Test fun createsInspectsAndClosesMission() = runBlocking {
        redirect("/mission/42/details/")
        reply("""{"mission":{"id":42,"name":"Coast","creator":"Lee","started":"10:00"},
            "me":"Lee","admin":true,"can_add_users":true,"can_add_organizations":true,
            "mission_users":[{"user_id":7,"user":"Lee","permissions":{"admin":true}}],
            "mission_organizations":[{"organization":{"id":8,"name":"CAP"},"permissions":{"add_user":true}}]}""")
        redirect("/smm/mission/42/details/")
        val id = client.createMission("Coast", "Air & sea")!!
        assertEquals(42L, id)
        val details = client.missionDetails(id)
        assertEquals("10:00", details.mission.started)
        assertTrue(details.members.single().permissions.admin)
        assertEquals("CAP", details.organizations.single().organization.name)
        client.closeMission(id)
        val create = server.takeRequest()
        assertEquals("/smm/mission/new/", create.target)
        assertEquals("mission_name=Coast&mission_description=Air+%26+sea", create.body!!.utf8())
        assertEquals("/smm/mission/42/details/", server.takeRequest().target)
        val close = server.takeRequest()
        assertEquals("POST", close.method)
        assertEquals("/smm/mission/42/close/", close.target)
        assertEquals(3, server.requestCount)
    }

    @Test fun acceptsJsonAndRejectsUnconfirmedCreation() {
        reply("""{"id":"42"}""")
        assertEquals(42L, runBlocking { client.createMission("Coast") })
        redirect("https://other.example/mission/42/details/")
        assertThrows(SmmHttpException::class.java) { runBlocking { client.createMission("Coast") } }
        reply("<html>Form rejected</html>")
        assertThrows(InvalidResponseException::class.java) { runBlocking { client.createMission("Coast") } }
        server.enqueue(MockResponse.Builder().code(204).build())
        assertNull(runBlocking { client.createMission("Coast") })
    }

    @Test fun managesOnlyMissionMemberships() = runBlocking {
        redirect("/mission/42/details/")
        redirect("/mission/42/details/")
        reply("")
        redirect("/mission/42/details/")
        client.addMissionMember(42, 7)
        client.addMissionOrganization(42, 8)
        client.setMissionMemberPermission(42, 7, MissionPermission.ADMIN, false)
        client.setMissionOrganizationPermission(42, 8, MissionPermission.ADD_USER, true)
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
}
