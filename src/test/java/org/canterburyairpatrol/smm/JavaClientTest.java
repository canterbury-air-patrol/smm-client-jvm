package org.canterburyairpatrol.smm;

import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.Test;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class JavaClientTest {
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
}
