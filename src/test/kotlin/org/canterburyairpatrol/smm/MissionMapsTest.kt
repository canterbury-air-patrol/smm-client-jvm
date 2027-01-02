package org.canterburyairpatrol.smm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class MissionMapsTest {
    private val server = MockWebServer()
    private val maps by lazy { SmmClient.withToken("http://127.0.0.1:${server.port}/smm", "device").maps }

    @Before fun start() = server.start()

    @After fun stop() = server.close()

    private fun reply(vararg features: String) {
        val body = """{"type":"FeatureCollection","features":[${features.joinToString(",")}]}"""
        server.enqueue(MockResponse.Builder().body(body).build())
    }

    private val point = """{"properties":{"pk":"17","label":"Base"},"geometry":{"type":"Point","coordinates":[172,-43]}}"""
    private val other = """{"id":18,"properties":{"label":"Hill"},"geometry":{"type":"Point","coordinates":[173,-44]}}"""

    @Test fun readsAllFeaturesAndSingleDetails() = runBlocking {
        reply(point, other)
        val features = maps.layer(4, MapLayer.WAYPOINTS)
        assertEquals(listOf(17L, 18L), features.map { it.id })
        assertEquals("Base", features.first().label)
        assertEquals(Waypoint(-44.0, 173.0), features.last().waypoints.single())
        assertEquals("/smm/mission/4/data/pois/current/", server.takeRequest().target)
        reply(point)
        assertEquals(features.first(), maps.feature(17))
        val request = server.takeRequest()
        assertEquals("/smm/data/usergeo/17/", request.target)
        assertEquals("application/json", request.headers["Accept"])
        assertEquals("Bearer device", request.headers["Authorization"])
    }

    @Test fun readsEmptyLayersAndPositionHistory() = runBlocking {
        for ((layer, path) in mapOf(
            MapLayer.LINES to "data/userlines/current",
            MapLayer.POLYGONS to "data/userpolygons/current",
            MapLayer.ASSET_POSITIONS to "data/assets/positions/latest",
            MapLayer.USER_POSITIONS to "data/users/positions/latest",
            MapLayer.SEARCHES_NOT_STARTED to "search/notstarted",
            MapLayer.SEARCHES_IN_PROGRESS to "search/inprogress",
            MapLayer.SEARCHES_COMPLETED to "search/completed",
        )) {
            reply()
            assertTrue(maps.layer(4, layer).isEmpty())
            assertEquals("/smm/mission/4/$path/", server.takeRequest().target)
        }
        reply(other)
        val from = Instant.parse("2026-01-01T01:02:03Z")
        assertEquals(18L, maps.userHistory(4, "A B", from).single().id)
        val user = server.takeRequest().url
        assertEquals("/smm/mission/4/data/user/A%20B/position/history/", user.encodedPath)
        assertEquals(from.toString(), user.queryParameter("from"))
        reply()
        assertTrue(maps.assetHistory(4, 7).isEmpty())
        assertEquals("/smm/mission/4/data/assets/7/position/history/", server.takeRequest().target)
    }

    @Test fun rejectsWrongFeatureAndMalformedLayers() {
        reply(other)
        assertThrows(InvalidResponseException::class.java) { runBlocking { maps.feature(17) } }
        reply(point)
        assertThrows(InvalidResponseException::class.java) { runBlocking { maps.layer(4, MapLayer.LINES) } }
        reply("{}", "{}")
        assertThrows(InvalidResponseException::class.java) { runBlocking { maps.layer(4, MapLayer.WAYPOINTS) } }
        reply(point, other)
        assertThrows(InvalidResponseException::class.java) { runBlocking { maps.feature(17) } }
    }

    @Test fun reportsUnreadableFeaturesWithoutLosingTheRest() = runBlocking {
        val line = """{"id":19,"properties":{},"geometry":{"type":"LineString","coordinates":[[1,2],[3,4]]}}"""
        reply(point, """{"id":20,"properties":{},"geometry":null}""", line, other)
        val layer = maps.layer(4, MapLayer.WAYPOINTS)
        assertEquals(listOf(17L, 18L), layer.map { it.id })
        assertEquals(
            listOf(RejectedFeature(1, "Invalid GeoJSON geometry"), RejectedFeature(2, "Invalid GeoJSON layer geometry")),
            layer.rejected,
        )
    }

    @Test fun createsReplacesAndDeletesUsingNewId() = runBlocking {
        reply(point)
        reply(other)
        server.enqueue(MockResponse.Builder().body("Deleted").build())
        val original = maps.createFeature(4, MapDrawing.waypoint(Waypoint(-43.0, 172.0), "Base & camp"))!!
        val create = server.takeRequest()
        assertEquals("/smm/mission/4/data/pois/create/", create.target)
        assertEquals("lat=-43.0&lon=172.0&label=Base+%26+camp", create.body!!.utf8())
        val edited = maps.replaceFeature(original.id, MapDrawing.waypoint(Waypoint(-44.0, 173.0), "Hill"))!!
        assertEquals("/smm/data/pois/17/replace/", server.takeRequest().target)
        assertEquals(18L, edited.id)
        maps.deleteFeature(edited.id)
        val delete = server.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals("/smm/data/usergeo/18/", delete.target)
    }

    @Test fun sendsOrderedVerticesWithoutDuplicatingClosure() = runBlocking {
        val a = Waypoint(-43.0, 172.0)
        val b = Waypoint(-44.0, 173.0)
        val c = Waypoint(-44.0, 172.0)
        val fields = "point0_lat=-43.0&point0_lng=172.0&point1_lat=-44.0&point1_lng=173.0"
        server.enqueue(MockResponse.Builder().code(204).build())
        assertNull(maps.createFeature(4, MapDrawing.line(listOf(a, b), "Route")))
        val line = server.takeRequest()
        assertEquals("/smm/mission/4/data/userlines/create/", line.target)
        assertEquals("points=2&label=Route&$fields", line.body!!.utf8())
        for (vertices in listOf(listOf(a, b, c), listOf(a, b, c, a))) {
            reply("""{"id":22,"properties":{},"geometry":{"type":"Polygon","coordinates":[[[172,-43],[173,-44],[172,-44],[172,-43]]]}}""")
            val result = maps.replaceFeature(21, MapDrawing.polygon(vertices, "Area"))!!
            assertEquals(4, result.waypoints.size)
            val polygon = server.takeRequest()
            assertEquals("/smm/data/userpolygons/21/replace/", polygon.target)
            assertEquals("points=3&label=Area&$fields&point2_lat=-44.0&point2_lng=172.0", polygon.body!!.utf8())
        }
    }

    @Test fun rejectsBadDrawingsAndReportsStaleEdits() {
        val a = Waypoint(0.0, 0.0)
        val b = Waypoint(1.0, 1.0)
        assertThrows(IllegalArgumentException::class.java) { MapDrawing.waypoint(Waypoint(91.0, 0.0), "") }
        assertThrows(IllegalArgumentException::class.java) { MapDrawing.line(listOf(a), "") }
        assertThrows(IllegalArgumentException::class.java) { MapDrawing.polygon(listOf(a, b, a), "") }
        server.enqueue(MockResponse.Builder().code(404).build())
        val error = assertThrows(SmmHttpException::class.java) {
            runBlocking { maps.replaceFeature(17, MapDrawing.waypoint(a, "New")) }
        }
        assertEquals(404, error.status)
        assertEquals(1, server.requestCount)
    }

    @Test fun fetchesGeotaggedImagesAndBothSizes() = runBlocking {
        val image = """{"id":9,"properties":{"pk":"9","description":"Creek","priority":true},
            "geometry":{"type":"Point","coordinates":[172,-43]}}"""
        for ((layer, filter) in listOf(MapLayer.IMAGES to "all", MapLayer.IMPORTANT_IMAGES to "important")) {
            reply(image)
            val item = maps.layer(4, layer).single()
            assertEquals("Creek", item.description)
            assertEquals(true, item.priority)
            assertEquals(Waypoint(-43.0, 172.0), item.waypoints.single())
            assertEquals("/smm/mission/4/image/list/$filter/", server.takeRequest().target)
        }
        val bytes = byteArrayOf(0, -1, 42)
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "image/jpeg")
                .body(okio.Buffer().write(bytes)).build(),
        )
        assertArrayEquals(bytes, maps.image(9, thumbnail = true))
        val thumb = server.takeRequest()
        assertEquals("/smm/image/9/thumbnail/", thumb.target)
        assertEquals("image/*", thumb.headers["Accept"])
        server.enqueue(MockResponse.Builder().body("original").build())
        val output = java.io.ByteArrayOutputStream()
        assertEquals(8L, maps.downloadImage(9, output))
        assertEquals("original", output.toString())
        assertEquals("/smm/image/9/full/", server.takeRequest().target)
    }

    @Test fun cancellingStopsDownload() = runBlocking {
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "image/png")
                .body("x".repeat(5000)).throttleBody(1000, 1, TimeUnit.SECONDS).build(),
        )
        val started = CompletableDeferred<Unit>()
        val output = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                super.write(b, off, len)
                started.complete(Unit)
            }
        }
        val download = CoroutineScope(Dispatchers.Default).async { maps.downloadImage(9, output) }
        started.await()
        withTimeout(1500) { download.cancelAndJoin() }
        assertTrue(download.getCompletionExceptionOrNull() is CancellationException)
        assertTrue(output.size() < 5000)
        // The client is still usable.
        reply()
        assertTrue(maps.layer(4, MapLayer.LINES).isEmpty())
    }

    @Test fun uploadsMultipartAndChangesPriorityWithSession() = runBlocking {
        server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "csrftoken=csrf; Path=/").build())
        server.enqueue(MockResponse.Builder().code(302).addHeader("Set-Cookie", "sessionid=b; Path=/").build())
        val session = SmmClient.login("http://127.0.0.1:${server.port}/smm", "user", "pass").maps
        server.takeRequest()
        server.takeRequest()
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/mission/4/map/").build())
        session.uploadImage(4, Waypoint(-43.0, 172.0), "Creek & bank", "view.jpg", "binary".toByteArray())
        val upload = server.takeRequest()
        assertEquals("POST", upload.method)
        assertEquals("/smm/mission/4/image/upload/", upload.target)
        assertEquals("csrf", upload.headers["X-CSRFToken"])
        assertTrue(upload.headers["Content-Type"]!!.startsWith("multipart/form-data"))
        val form = upload.body!!.utf8()
        for ((name, value) in mapOf("latitude" to "-43.0", "longitude" to "172.0", "description" to "Creek & bank")) {
            assertTrue(form.contains("name=\"$name\"\r\n\r\n$value\r\n"))
        }
        assertTrue(form.contains("name=\"file\"; filename=\"view.jpg\""))
        assertTrue(form.contains("Content-Type: image/jpeg"))
        assertTrue(form.contains("\r\n\r\nbinary\r\n"))
        for (priority in listOf(true, false)) {
            server.enqueue(MockResponse.Builder().body("Done").build())
            session.setImagePriority(9, priority)
            val change = server.takeRequest()
            assertEquals("PATCH", change.method)
            assertEquals("/smm/image/9/priority/", change.target)
            assertEquals("csrf", change.headers["X-CSRFToken"])
            assertEquals("""{"priority":$priority}""", change.body!!.utf8())
        }
    }

    @Test fun imageErrorsDoNotFollowLoginOrReturnHtml() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/accounts/login/").build())
        val failure = assertThrows(SmmHttpException::class.java) {
            runBlocking { maps.uploadImage(4, Waypoint(0.0, 0.0), "Base", "base.png", byteArrayOf(1)) }
        }
        assertEquals(302, failure.status)
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/html").body("login").build())
        assertThrows(InvalidResponseException::class.java) { runBlocking { maps.image(9) } }
        assertEquals(2, server.requestCount)
    }
}
