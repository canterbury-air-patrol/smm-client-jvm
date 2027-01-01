package org.canterburyairpatrol.smm;

import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.Test;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class JavaClientTest {
    @Test public void cancellingAnActionAbortsItsRequest() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(5000);
            SmmClient client = SmmClient.withToken("http://127.0.0.1:" + server.getLocalPort(), "device");
            CompletableFuture<Void> deletion = client.getSearches().deleteAsync(31);
            try (Socket connection = server.accept()) {
                connection.setSoTimeout(5000);
                InputStream request = connection.getInputStream();
                assertTrue(request.read() >= 0);
                deletion.cancel(true);
                // The stream ends only if the client hangs up. Otherwise this read times out.
                request.transferTo(OutputStream.nullOutputStream());
            }
        }
    }

    @Test public void readsTokenGrant() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().body("""
                {"scope_type":"asset","asset_id":42,"can_write":true}
                """).build());
            SmmClient client = SmmClient.withToken("http://127.0.0.1:" + server.getPort(), "device");
            TokenInfo grant = client.tokenInfoAsync().get(5, TimeUnit.SECONDS);
            assertEquals(Long.valueOf(42), grant.getAssetId());
            assertTrue(grant.getCanWrite());
        }
    }

    @Test public void acceptsSearchAndReadsWaypoints() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().body("{\"object_url\":\"/search/31/\"}").build());
            server.enqueue(new MockResponse.Builder().body("""
                {"features":[{"id":31,"properties":{},"geometry":{"type":"Point","coordinates":[172,-43]}}]}
                """).build());
            server.enqueue(new MockResponse.Builder().body("Completed").build());
            SmmClient client = SmmClient.withToken("http://127.0.0.1:" + server.getPort(), "device");
            SearchOffer offer = client.getSearches().nextAsync(7, -43, 172).get(5, TimeUnit.SECONDS);
            SearchData search = client.getSearches().beginAsync(offer.getId(), 7).get(5, TimeUnit.SECONDS);
            assertEquals(-43, search.getWaypoints().get(0).getLatitude(), 0);
            client.getSearches().finishAsync(search.getId(), 7).get(5, TimeUnit.SECONDS);
        }
    }

    @Test public void readsMapFeatureAndDownloadsImage() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().body("""
                {"features":[{"id":7,"properties":{"description":"Hill","priority":true},
                  "geometry":{"type":"Point","coordinates":[172,-43]}}]}
                """).build());
            server.enqueue(new MockResponse.Builder().body("image").build());
            MissionMaps maps = SmmClient.withToken("http://127.0.0.1:" + server.getPort(), "device").getMaps();
            MapFeature photo = maps.layerAsync(1, MapLayer.IMAGES).get(5, TimeUnit.SECONDS).get(0);
            assertEquals("Hill", photo.getDescription());
            assertArrayEquals("image".getBytes(), maps.imageAsync(photo.getId()).get(5, TimeUnit.SECONDS));
        }
    }

    @Test public void plansAndQueuesSearch() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().body("""
                {"features":[{"id":31,"properties":{},"geometry":{"type":"LineString","coordinates":[[1,2],[3,4]]}}]}
                """).build());
            server.enqueue(new MockResponse.Builder().body("Success").build());
            SmmClient client = SmmClient.withToken("http://127.0.0.1:" + server.getPort(), "device");
            SearchPlan plan = SearchPlan.expandingBox(3, 7, 20, 4);
            SearchData saved = client.getSearches().createAsync(plan).get(5, TimeUnit.SECONDS);
            client.getSearches().queueAsync(saved.getId()).get(5, TimeUnit.SECONDS);
            assertEquals(31L, saved.getId());
        }
    }

    @Test public void respondsAndReadsTimeline() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().body("""
                {"command":{"id":7,"action":"RTL","response":{"type":"ACK","set":"2026-02-01T12:00:00Z"}}}
                """).build());
            server.enqueue(new MockResponse.Builder().body("Done").build());
            server.enqueue(new MockResponse.Builder().body("""
                {"mission":{"id":5,"name":"Coast","creator":"Sam"},"timeline":[]}
                """).build());
            SmmClient client = SmmClient.withToken("http://127.0.0.1:" + server.getPort(), "device");
            AssetCommand command = client.getAssets().respondToCommandAsync(3, 7, "ACK").get(5, TimeUnit.SECONDS);
            assertTrue(command.getHasResponse());
            client.getTimeline().addAsync(5, "Returning").get(5, TimeUnit.SECONDS);
            MissionTimeline timeline = client.getTimeline().getAsync(5).get(5, TimeUnit.SECONDS);
            assertTrue(timeline.getEntries().isEmpty());
        }
    }
}
