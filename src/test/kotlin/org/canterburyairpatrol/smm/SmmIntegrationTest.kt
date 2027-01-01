package org.canterburyairpatrol.smm

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** Run with test-integration.sh against a disposable, locally provisioned SMM. */
class SmmIntegrationTest {
    private val address = checkNotNull(System.getenv("SMM_TEST_ADDRESS")) { "Run ./test-integration.sh" }
    private val url = "http://$address"
    private val origin = Waypoint(-43.5, 172.6)
    private val position = Position(origin.latitude, origin.longitude, 40.0, 90, 3)

    private suspend fun login(): SmmClient {
        require(address.matches(Regex("""127\.0\.0\.1:[0-9]+""")))
        return SmmClient.login(url, "jvm-operator", System.getenv("SMM_TEST_PASSWORD"))
    }

    @Test fun missionAndDeviceWorkflow() = runBlocking {
        val client = login()
        val asset = client.assets().single { it.name == "JVM Tracker" }
        val device = SmmClient.withToken(url, System.getenv("SMM_TEST_TOKEN"))
        val grant = device.tokenInfo()
        assertEquals("asset", grant.scopeType)
        assertEquals(asset.id, grant.assetId)
        assertTrue(grant.canRead && grant.canWrite)
        val id = checkNotNull(client.createMission("Integration flight", "SMM JVM"))
        assertTrue(client.missionDetails(id).admin)
        assertTrue(client.activeMissions().any { it.id == id })
        val ready = client.assetStatusValues().single { it.name == "JVM Ready" }
        client.setAssetStatus(asset.id, ready.id, "Checked")
        assertEquals(ready.name, client.assetStatus(asset.id)?.status)
        client.addMissionAsset(id, asset.id)
        assertEquals(asset.id, client.missionAssets(id).single().id)
        assertEquals(id, device.assetMission(asset.id).missionId)
        val searching = client.missionAssetStatusValues().single { it.name == "JVM Searching" }
        client.setMissionAssetStatus(id, asset.id, searching.id, "Airborne")
        assertEquals(searching.name, client.missionAssetStatus(id, asset.id)?.status)

        val options = client.assetCommandOptions(id)
        assertTrue("GOTO" in options.requiresPosition)
        client.setAssetCommand(id, asset.id, "GOTO", "Inspect", origin)
        val command = checkNotNull(device.reportAssetPosition(asset.id, position))
        assertEquals("GOTO", command.action)
        val reply = device.respondToAssetCommand(asset.id, checkNotNull(command.id), "ACK", "Received")
        assertEquals("Received", reply?.response?.message)
        assertEquals(origin, client.maps.assetHistory(id, asset.id).single().waypoints.single())
        device.reportAssetPosition(asset.id, Position(-43.6, 172.7))
        val track = client.maps.assetHistory(id, asset.id)
        assertEquals(listOf(Waypoint(-43.6, 172.7), origin), track.map { it.waypoints.single() })
        val nextMillisecond = checkNotNull(track.last().createdAt).plusMillis(1)
        assertEquals(track.take(1), client.maps.assetHistory(id, asset.id, nextMillisecond))
        val latest = client.maps.layer(id, MapLayer.ASSET_POSITIONS).single()
        assertEquals(Waypoint(-43.6, 172.7), latest.waypoints.single())
        assertNull(latest.properties["heading"])
        assertTrue(checkNotNull(latest.createdAt) >= checkNotNull(command.issued))

        val point = checkNotNull(client.maps.createFeature(id, MapDrawing.waypoint(origin, "Datum")))
        val plan = SearchPlan.sector(point.id, asset.typeId, 100)
        val preview = client.previewSearch(plan)
        val search = checkNotNull(client.createSearch(plan, "sector-1"))
        assertEquals(preview.waypoints, search.waypoints)
        assertEquals(search.id, client.createSearch(plan, "sector-1")?.id)
        client.queueSearch(search.id, asset.id)
        assertEquals(search.id, device.nextSearch(asset.id, origin.latitude, origin.longitude)?.id)
        assertEquals(search.id, device.beginSearch(search.id, asset.id)?.id)
        assertEquals(search.waypoints, device.search(search.id)?.waypoints)
        device.finishSearch(search.id, asset.id)
        assertEquals(search.id, client.maps.layer(id, MapLayer.SEARCHES_COMPLETED).single().id)
        assertTrue(client.missionTimeline(id, TimelineFilter(action = "acr")).entries.any { it.eventTypeCode == "acr" })
        client.closeMission(id)
        assertNotNull(client.missionDetails(id).mission.closed)
        assertNull(client.assetMission(asset.id).missionId)
    }

    @Test fun createsAndListsMissionsWithToken() = runBlocking {
        val client = SmmClient.withToken(url, System.getenv("SMM_TEST_MISSION_TOKEN"))
        val id = checkNotNull(client.createMission("Token flight", "Created by a token"))
        assertEquals("Token flight", client.activeMissions().single { it.id == id }.name)
    }

    @Test fun editsDrawingsAndNotes() = runBlocking {
        val client = login()
        val id = checkNotNull(client.createMission("Field notes"))
        val maps = client.maps
        val vertices = listOf(origin, Waypoint(-43.51, 172.61), Waypoint(-43.51, 172.6))
        val line = checkNotNull(maps.createFeature(id, MapDrawing.line(vertices, "Track")))
        val area = checkNotNull(maps.createFeature(id, MapDrawing.polygon(vertices, "Area")))
        assertEquals(vertices, maps.feature(line.id).waypoints)
        assertEquals(vertices + origin, maps.layer(id, MapLayer.POLYGONS).single().waypoints)
        val edited = checkNotNull(maps.replaceFeature(line.id, MapDrawing.line(vertices.reversed(), "Return")))
        assertNotEquals(line.id, edited.id)
        assertEquals(edited.id, maps.layer(id, MapLayer.LINES).single().id)
        maps.deleteFeature(area.id)
        assertTrue(maps.layer(id, MapLayer.POLYGONS).isEmpty())

        client.addTimelineEntry(id, "Crew arrived", "/data/usergeo/${edited.id}/")
        val filter = TimelineFilter(action = "usr")
        val note = client.missionTimeline(id, filter).entries.single()
        assertTrue(note.canEdit)
        client.updateTimelineEntry(id, note.id, "Crew departed", "")
        assertEquals("Crew departed", client.missionTimeline(id, filter).entries.single().message)
        client.deleteTimelineEntry(id, note.id)
        assertTrue(client.missionTimeline(id, filter).entries.isEmpty())
    }

    @Test fun uploadsAndRetrievesPhoto() = runBlocking {
        val client = login()
        val id = checkNotNull(client.createMission("Photo test"))
        val image = ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(256, 128, BufferedImage.TYPE_INT_RGB), "png", this)
        }.toByteArray()
        val maps = client.maps
        maps.uploadImage(id, origin, "Crossing", "crossing.png", image)
        val photo = maps.layer(id, MapLayer.IMAGES).single()
        assertEquals(origin, photo.waypoints.single())
        assertArrayEquals(image, maps.image(photo.id))
        assertEquals(128, ImageIO.read(maps.image(photo.id, thumbnail = true).inputStream()).width)
        maps.setImagePriority(photo.id, true)
        assertEquals(photo.id, maps.layer(id, MapLayer.IMPORTANT_IMAGES).single().id)
    }
}
