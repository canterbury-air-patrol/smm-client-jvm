package org.canterburyairpatrol.smm

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.Instant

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
        reply(point, "{}")
        assertThrows(InvalidResponseException::class.java) { runBlocking { maps.layer(4, MapLayer.WAYPOINTS) } }
    }
}
