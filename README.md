# SMM client for Kotlin and Java

A JVM library for Search Management Map (SMM). It targets Java 17 and has no Android SDK dependency. Each client represents a single server and session or device token.

## Local development

Use JDK 17 or newer with the Gradle wrapper. Run `./gradlew build` for the library and local HTTP tests. The tests do not require an SMM account.

To consume a checkout directly, add `includeBuild("../smm-client-jvm")` to the consumer's `settings.gradle.kts`, adjusting the path as needed. Add this dependency to its build script.

```kotlin
dependencies {
    implementation("org.canterburyairpatrol:smm-client-jvm:0.1.0-SNAPSHOT")
}
```

Alternatively, run `./gradlew publishToMavenLocal` and enable `mavenLocal()` in the consumer. No remote release is required.

## Kotlin

Call from a coroutine. Reuse the returned client to keep the session cookies.

```kotlin
import org.canterburyairpatrol.smm.Position
import org.canterburyairpatrol.smm.SmmClient

suspend fun track(url: String, username: String, password: String, assetId: Long) {
    val client = SmmClient.login(url, username, password)
    val assets = client.assets()
    val missions = client.activeMissions()
    val details = client.asset(assetId)
    val assignment = client.assetMission(assetId)
    val position = Position(-43.5, 172.6, altitude = 35.0, heading = 270, fix = 3)
    val command = client.reportAssetPosition(assetId, position)
    println(command?.actionText)
}
```

Use `reportUserPosition(missionId, username, position)` for the signed-in user's track in an open mission. Coordinates are decimal degrees, altitude is in metres and heading is in degrees.

## Java

The methods ending in `Async` return `CompletableFuture`. For session login use `SmmClient.loginAsync(url, username, password)`. For a device, supply the raw token without a Bearer prefix.

```java
import org.canterburyairpatrol.smm.SmmClient;

SmmClient client = SmmClient.withToken(url, token);
client.tokenInfoAsync().thenAccept(grant -> {
    if ("asset".equals(grant.getScopeType()) && grant.getCanWrite()) {
        System.out.println(grant.getAssetId());
    }
});
```

## Behaviour

- Use the final HTTPS base URL, including any deployment path. HTTP is supported only on 127.0.0.1 for tests. Redirects are never followed.
- Login uses Django's CSRF and session cookies. A rejected login raises `LoginException`. HTTP failures raise `SmmHttpException` with a status code. Handle I/O failures and sign in again if a session expires.
- Token authentication is checked on the first request. Token permissions and mission assignments are controlled by SMM.
- A null result from asset position reporting means no command was returned. An unassigned asset can receive `Continue` without the position being stored.
- Asset mission context includes current and queued search IDs. Search acceptance, waypoints and completion are outside this initial API.

The initial endpoint definitions are based on the GPLv2 SMM Android client. See LICENSE.
