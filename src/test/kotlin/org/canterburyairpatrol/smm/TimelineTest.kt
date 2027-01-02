package org.canterburyairpatrol.smm

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.Instant

class TimelineTest {
    private val server = MockWebServer()
    private val base get() = "http://127.0.0.1:${server.port}/smm"
    private val client by lazy { SmmClient.withToken(base, "device") }
    private val start = Instant.parse("2026-02-01T10:00:00Z")
    private val mission = """{"id":5,"name":"Coast","creator":"Sam"}"""

    @Before fun startServer() = server.start()

    @After fun stopServer() = server.close()

    private fun reply(body: String) = server.enqueue(MockResponse.Builder().body(body).build())

    @Test fun fetchesTimelineWithFiltersAndPermissions() = runBlocking {
        reply(
            """{"mission":$mission,"timeline":[
            {"id":4,"creator":"Lee","timestamp":"$start","event_type_code":"acs","event_type":"Asset Command Sent",
             "message":"Return","url":null,"can_edit":false},
            {"id":9,"creator":"Sam","timestamp":"$start","event_type_code":"usr","event_type":"User defined Event",
             "message":"Observation","url":"/image/9/full/","can_edit":true}]}""",
        )
        val result = client.timeline.get(5)
        assertEquals("Coast", result.mission.name)
        assertEquals(listOf(4L, 9L), result.entries.map { it.id })
        assertEquals("acs", result.entries.first().eventTypeCode)
        assertNull(result.entries.first().url)
        assertFalse(result.entries.first().canEdit)
        assertTrue(result.entries.last().canEdit)
        assertEquals("/image/9/full/", result.entries.last().url)
        assertEquals("/smm/mission/5/timeline/?order=desc", server.takeRequest().target)

        reply("""{"mission":$mission,"timeline":[]}""")
        val end = start.plusSeconds(3600)
        val filter = TimelineFilter(start, end, "A B", "acr", "a+b & c", TimelineOrder.ASC)
        assertTrue(client.timeline.get(5, filter).entries.isEmpty())
        val request = server.takeRequest()
        assertEquals("Bearer device", request.headers["Authorization"])
        assertEquals(start.toString(), request.url.queryParameter("start"))
        assertEquals(end.toString(), request.url.queryParameter("end"))
        assertEquals("A B", request.url.queryParameter("user"))
        assertEquals("acr", request.url.queryParameter("action"))
        assertEquals("a+b & c", request.url.queryParameter("q"))
        assertEquals("asc", request.url.queryParameter("order"))
    }

    @Test fun keepsReadableEntries() = runBlocking {
        reply(
            """{"mission":$mission,"timeline":[{"id":3},
            {"id":4,"creator":"Lee","timestamp":"$start","event_type_code":"usr","event_type":"User","message":"Hi","can_edit":false}]}""",
        )
        val entries = client.timeline.get(5).entries
        assertEquals(4L, entries.single().id)
        assertEquals(0, entries.rejected.single().index)
    }

    @Test fun sessionWritesUseCsrfAndPartialUpdates() = runBlocking {
        server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "csrftoken=a; Path=/").build())
        server.enqueue(MockResponse.Builder().code(302).addHeader("Set-Cookie", "sessionid=b; Path=/").build())
        val session = SmmClient.login(base, "Sam", "pass")
        server.takeRequest()
        server.takeRequest()
        reply("Done")
        reply("""{"status":"updated"}""")
        server.enqueue(MockResponse.Builder().code(204).build())
        session.timeline.add(5, "A & B", "/image/9/full/", start)
        session.timeline.update(5, 9, url = "", timestamp = start.plusSeconds(60))
        session.timeline.delete(5, 9)
        val post = server.takeRequest()
        assertEquals("POST", post.method)
        assertEquals("/smm/mission/5/timeline/", post.target)
        assertEquals("message=A+%26+B&url=%2Fimage%2F9%2Ffull%2F&timestamp=2026-02-01T10%3A00%3A00Z", post.body!!.utf8())
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals("/smm/mission/5/timeline/9/", patch.target)
        val changes = parseJson(patch.body!!.utf8()).jsonObject
        assertEquals("", changes["url"].stringOrNull())
        assertEquals(start.plusSeconds(60).toString(), changes["timestamp"].stringOrNull())
        assertFalse("message" in changes)
        val delete = server.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals(patch.target, delete.target)
        for (request in listOf(post, patch, delete)) assertEquals("a", request.headers["X-CSRFToken"])
    }

    @Test fun rejectsInvalidRequestsResponsesAndForbiddenEdits() {
        assertThrows(IllegalArgumentException::class.java) { TimelineFilter(start.plusSeconds(1), start) }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { client.timeline.add(5, " ") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { client.timeline.update(5, 9) } }
        assertEquals(0, server.requestCount)
        reply("""{"mission":$mission,"timeline":[{}]}""")
        assertThrows(InvalidResponseException::class.java) { runBlocking { client.timeline.get(5) } }
        reply("Failed")
        assertThrows(InvalidResponseException::class.java) { runBlocking { client.timeline.add(5, "Test") } }
        server.enqueue(MockResponse.Builder().code(403).build())
        val error = assertThrows(SmmHttpException::class.java) {
            runBlocking { client.timeline.update(5, 9, "Edit") }
        }
        assertEquals(403, error.status)
    }
}
