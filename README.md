# SMM client for Kotlin and Java

A JVM library for Search Management Map (SMM). It targets Java 17 and has no Android SDK dependency. Each client represents a single server and session or device token.

## Local development

Use JDK 17 or newer with the Gradle wrapper. Run `./gradlew build` for the library and local HTTP tests. The tests do not require an SMM account.

The build checks formatting with ktlint. Run `./gradlew ktlintFormat` to fix most problems.

The build also compares the public API with `api/smm-client-jvm.api`. After an intended change, run `./gradlew updateKotlinAbi` and commit the updated file so that reviewers can see what callers will notice.

To consume a checkout directly, add `includeBuild("../smm-client-jvm")` to the consumer's `settings.gradle.kts`, adjusting the path as needed. Add this dependency to its build script.

```kotlin
dependencies {
    implementation("org.canterburyairpatrol:smm-client-jvm:0.1.0-SNAPSHOT")
}
```

Alternatively, run `./gradlew publishToMavenLocal` and enable `mavenLocal()` in the consumer. No remote release is required.

## Live integration tests

GitHub Actions runs the live SMM and PostGIS tests alongside the regular JVM tests on pull requests, on `main` and weekly. It tests both the pinned server and the latest published one.

Run `./test-integration.sh` with Docker Compose v2 or newer, Bash, OpenSSL and JDK 17 or newer. The script starts SMM and PostGIS in a unique Compose project, publishes SMM on a random loopback port and keeps the database private. It seeds a test operator, asset, status choices and disposable device token. On exit it removes the project containers, network and database volume.

The tests exercise login, asset token access, mission operations, status changes, commands, tracking, search planning and execution, map edits, timeline notes and image uploads. The HTML report is in `build/reports/tests/integrationTest/index.html`. Regular `./gradlew build` runs without Docker.

The default image is pinned to the tested SMM release digest. Set `SMM_IMAGE` to test another token-capable image, for example `SMM_IMAGE=canterburyairpatrol/search-management-map:latest ./test-integration.sh`.

## Kotlin

Call from a coroutine on any thread, including a UI thread. Reuse the returned client to keep the session cookies.

```kotlin
import org.canterburyairpatrol.smm.Position
import org.canterburyairpatrol.smm.SmmClient

suspend fun track(url: String, username: String, password: String, assetId: Long) {
    val client = SmmClient.login(url, username, password)
    val assets = client.assets.list()
    val missions = client.missions.active()
    val details = client.assets.get(assetId)
    val assignment = client.assets.mission(assetId)
    val position = Position(-43.5, 172.6, altitude = 35.0, heading = 270, fix = 3)
    val report = client.assets.reportPosition(assetId, position)
    if (!report.recorded) println("Not on a mission, so this position was not stored")
    println(report.command?.actionText)
}
```

Use `missions.reportUserPosition(missionId, username, position)` for the signed-in user's track in an open mission. Coordinates are decimal degrees, altitude is in metres and heading is from 0 to 360 degrees. Altitude, heading and fix are optional. Omit any the device cannot measure.

Operations are grouped as `client.assets`, `client.missions`, `client.searches`, `client.timeline` and `client.maps`. Java callers use `client.getAssets()` and so on.

### Sessions

A session stays valid on the server after `close()`. Call `logout()` to end it. To keep a user signed in between runs, save `client.session` and restore it with `withSession`. Anyone holding the session has the user's access, so store it as carefully as a password.

```kotlin
val saved = client.session // Null for a token client.
// In a later run:
val client = SmmClient.withSession(url, SmmSession(savedId, savedCsrfToken))
```

An expired session raises `SessionExpiredException` on the first request.

### Lifecycle and HTTP settings

`SmmClient` is `AutoCloseable`. Call `close()` when finished with it, or wrap it in `use`. Idle connection threads can otherwise keep a command-line program running for about a minute.

Pass your own `OkHttpClient` to set timeouts, trust a private certificate authority, add logging or share connections between clients. You remain responsible for shutting it down. Redirects stay disabled and its cookies are ignored.

Reads are retried when a connection fails, for example because the server closed it while idle. Requests that change data are sent at most once, so check the current state before repeating one that failed.

```kotlin
val http = OkHttpClient.Builder().callTimeout(Duration.ofSeconds(20)).build()
val client = SmmClient.withToken(url, token, http)
```

## Asset status and commands

Use `assets.statusValues()` to find a global status ID, then call `assets.setStatus(assetId, valueId, notes)`. Read the current status with `assets.status(assetId)` or poll the current command with `assets.command(assetId)`. Both return null when unset. Commands include the issuer and recorded response when available. If the server supplies only display text, `action` is empty and `actionText` contains that text.

Use `missions.commandOptions(missionId)` for eligible assets, command codes and labels, and the codes in `requiresPosition`. Read an assignment’s status with `missions.assetStatus(missionId, assetId)`. It returns null on HTTP 404, which can mean the status is unset or the assignment is unavailable.

```kotlin
val command = client.assets.command(assetId)
if (command != null && !command.hasResponse) {
    command.id?.let { id ->
        val current = client.assets.respondToCommand(assetId, id, "ACK", "Received")
        println(current?.response?.takeIf { current.id == id })
    }
}
```

Use a response type agreed with your team (up to ten characters). SMM stores the first response and returns the latest command. Compare IDs before displaying a reply. The response timestamp determines `hasResponse`.

## Mission timeline

```kotlin
client.timeline.add(missionId, "Crew reached the river crossing")
val filter = TimelineFilter(action = "usr", order = TimelineOrder.ASC)
val timeline = client.timeline.get(missionId, filter)
for (entry in timeline.entries) {
    println("${entry.timestamp} ${entry.creator} ${entry.message}")
}
```

- Omit the filter for newest first. `TimelineFilter` supports inclusive `start` and `end` instants, username (`user`), action code or label, message or URL text (`query`), and order. Use `acs` for commands sent, `acr` for replies and `mas` for assignment status changes.
- Supply an optional URL and `Instant` to `timeline.add`. SMM uses server time by default and confirms creation without returning an ID. Reload the timeline to obtain entry IDs.
- Check `entry.canEdit` before offering edits or deletion. On an open mission, the author or a mission administrator can change manual entries. Use `timeline.update(missionId, entry.id, message = "Corrected note")` or `timeline.delete(missionId, entry.id)`. Omitted fields stay unchanged. Pass `url = ""` to clear a link.
- Java callers can use `timeline.getAsync(missionId)`, `timeline.addAsync`, `timeline.updateAsync` and `timeline.deleteAsync`.

## Mission lifecycle

Use `SmmClient.withToken(url, rawToken)` for token authentication and `tokenInfo()` to inspect the grant. Server versions that restrict mission creation and listing to sessions return HTTP 403 for those token requests. Use `SmmClient.login` on those versions. The client never silently switches authentication methods. Search previews require read access to the drawing’s mission, and saving also requires write access and mission membership.

Use `missions.create(name, description)` to obtain a mission ID. The description is optional. An empty creation response such as HTTP 204 returns null. Check `missions.list()` before retrying an uncertain submission. `missions.details(id)` returns the mission, caller permissions and memberships.

Add existing users and organizations with `missions.addMember(id, userId)` and `missions.addOrganization(id, organizationId)`. Use `missions.setMemberPermission` or `missions.setOrganizationPermission` with the mission ID, user or organization ID, a `MissionPermission` and a boolean. Only individual members can receive `ADMIN`. These methods affect the selected mission only.

Administrators can call `missions.close(id)` to close the mission and release its assigned assets.

## Mission assignments

- `missions.list()` lists all missions. Use `MissionFilter.ACTIVE` or `MissionFilter.CLOSED` to filter them.
- `missions.assets(missionId)` lists current assignments. Pass `includeRemoved = true` to include past assignments. Use `assets.types()` to list asset types.
- `missions.addAsset(missionId, assetId)` assigns an asset. `missions.removeAsset(missionId, assetId)` ends the assignment.
- Assignment statuses have their own catalog. Use `missions.assetStatusValues()` and `missions.setAssetStatus(missionId, assetId, valueId, notes)`.
- `missions.commandAsset(missionId, assetId, command, reason, point)` issues a command by code. Supply a `Waypoint(latitude, longitude)` for commands that require a destination and omit it otherwise.

## Planning searches

The source drawing determines the mission. Use its current ID and an existing asset type ID. All distances are in metres.

| Source | SearchPlan factory |
| --- | --- |
| Waypoint | `sector(waypointId, assetTypeId, sweepWidth)` |
| Waypoint | `expandingBox(waypointId, assetTypeId, sweepWidth, iterations, firstBearing)` |
| Line | `trackline(lineId, assetTypeId, sweepWidth)` |
| Line | `shoreline(lineId, assetTypeId, sweepWidth)` |
| Line | `creepingLineTrack(lineId, assetTypeId, sweepWidth, width)` |
| Polygon | `creepingLinePolygon(polygonId, assetTypeId, sweepWidth)` |

```kotlin
val plan = SearchPlan.expandingBox(waypointId, assetTypeId, sweepWidth = 100, iterations = 4)
val preview = client.searches.preview(plan) // No search is saved.
println(preview.waypoints)

// After reviewing the preview, save the plan and queue it for its asset type.
val saved = client.searches.create(plan, idempotencyKey = requestKey)
if (saved != null) client.searches.queue(saved.id)
```

The first bearing defaults to zero degrees. The optional idempotency key identifies one creation request. Generate a fresh key for each intended search and reuse it for retries of the same plan on servers supporting this header. HTTP 204 returns null. Check the mission search layers before resubmitting an uncertain request.

- `searches.unqueue(id)` removes a queued search from the queue.
- `searches.abandon(id, reason)` issues a command to release the asset conducting a search. Supply a nonblank reason.
- `searches.delete(id)` removes a search when its state permits deletion.

## Asset searches

Use a session or an asset token with read and write access. The server gives priority to current and queued searches before looking for nearby work.

```kotlin
val offer = client.searches.next(assetId, position.latitude, position.longitude)
if (offer != null) {
    val search = client.searches.begin(offer.id, assetId)
    search?.waypoints?.forEach { println(it) }
    // Call client.searches.finish(offer.id, assetId) once the work is complete.
}
```

- Offer distance, length and sweep width are in metres when supplied. Discovery returns null for no suitable search (including HTTP 404).
- Use `searches.get(id)` to reload a search. Asset tokens may need to begin it first. Empty feature collections and unavailable assignments return null.
- Waypoints are in GeoJSON traversal order with named latitude and longitude fields. Use `rawGeometry` for altitude, separate lines and polygon rings. Its numbers are always `Double`. The first feature's metadata is in `properties`.
- With queue permissions, use `searches.queue(id, assetId)` for one asset or `searches.queue(id)` for its type.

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

- Use the final HTTPS base URL, including any deployment path. Plain HTTP is accepted only for local development, on `localhost`, `127.0.0.1`, `[::1]` and the Android emulator's host alias `10.0.2.2`. Redirects are never followed.
- Login uses Django's CSRF and session cookies. A rejected login raises `LoginException`. HTTP failures raise `SmmHttpException` with a `status`, and the server's `code`, `reason` and field `errors` when supplied. An expired session raises its subclass `SessionExpiredException`. Sign in again to continue. Handle other I/O failures as `IOException`.
- Token authentication is checked on the first request. Token permissions and mission assignments are controlled by SMM.
- SMM discards positions from an asset that is not on a mission. Check `recorded` on the result of `assets.reportPosition` and warn the operator when it is false. Its `command` is null when the asset has none.
- Only the library constructs response models, so later versions can add fields without breaking compiled callers.
- Missions, assets, timeline entries and map features are returned as a `PartialList`. If some items cannot be read, the rest are still returned and the failures are listed in `rejected`. Warn the operator when it is not empty. A response with no readable items raises `InvalidResponseException`.
- Response timestamps are `java.time.Instant` values. Map features expose theirs as `createdAt`.
- Asset mission context includes current and queued search IDs.

## Mission maps

Use `client.maps.layer(missionId, MapLayer.WAYPOINTS)` to fetch all current points of interest. Other layers include `LINES`, `POLYGONS`, `ASSET_POSITIONS`, `USER_POSITIONS`, `SEARCHES_NOT_STARTED`, `SEARCHES_IN_PROGRESS` and `SEARCHES_COMPLETED`. Empty layers return an empty list.

Each `MapFeature` exposes its ID, label, geometry type, ordered waypoints, properties and raw geometry. Use `client.maps.feature(id)` for a single user-drawn feature. Search and position IDs belong to separate resources.

Use `assetHistory(missionId, assetId)` and `userHistory(missionId, username)` on `client.maps` for tracks with the newest position first. Use `asReversed()` to draw them in travel order. Supply an optional `Instant` to fetch later samples. SMM rounds returned times down to a millisecond, so polling from the last `createdAt` can repeat that sample. Discard IDs you already have. Java callers use `client.getMaps().layerAsync(missionId, MapLayer.LINES)` and the equivalent async methods.

### Drawing and editing

```kotlin
val maps = client.maps
val base = maps.createFeature(missionId, MapDrawing.waypoint(Waypoint(-43.5, 172.6), "Base"))
if (base != null) {
    val moved = maps.replaceFeature(base.id, MapDrawing.waypoint(Waypoint(-43.51, 172.61), "New base"))
    println(moved?.id)
}
```

Use `MapDrawing.line(points, label)` for lines and `MapDrawing.polygon(points, label)` for polygons. Supply one exterior ring, open or closed. Replacement sends the full geometry and label of the same type and returns a **new ID**. Use the new ID for subsequent edits or `deleteFeature(id)`. If a write returns HTTP 204, the result is null. Refresh the layer before editing again.

### Geotagged images

```kotlin
val maps = client.maps
maps.uploadImage(missionId, Waypoint(-43.5, 172.6), "Creek crossing", java.io.File("creek.jpg"))
val photos = maps.layer(missionId, MapLayer.IMAGES)
for (photo in photos) {
    val preview = maps.image(photo.id, thumbnail = true)
    println("${photo.description} at ${photo.waypoints.single()} (${preview.size} bytes)")
}
```

- Upload a file or pass a filename and byte array. Keep the original image extension. Upload confirms success without returning an ID, so refresh the image layer to locate the new photo.
- `image(id)` returns the original bytes. For large files, `downloadImage(id, outputStream)` streams to a caller-owned stream and returns the number of bytes written.
- Read `photo.priority`, call `setImagePriority(photo.id, true)` or pass false to clear it. Use `MapLayer.IMPORTANT_IMAGES` to fetch priority images only. Image IDs are separate from drawing IDs.

## Releasing to Maven Central

A stable Git tag such as `v0.1.0` publishes `org.canterburyairpatrol:smm-client-jvm:0.1.0`.
Local builds keep the snapshot version. Consumers can use the published version
with `mavenCentral()` once the release is available.

### One-time setup

The GitHub Actions environment `maven-central` accepts deployments only from `v*` tags,
and only repository administrators can create, move or delete those tags. Add these
environment secrets in GitHub Settings.

| Secret | Value |
| --- | --- |
| `MAVEN_CENTRAL_USERNAME` | Username from a [Central Portal user token](https://central.sonatype.org/publish/generate-portal-token/) with access to `org.canterburyairpatrol` |
| `MAVEN_CENTRAL_PASSWORD` | Password from the same token |
| `SIGNING_KEY` | Full ASCII-armored private key from `gpg --armor --export-secret-keys KEY_ID` |
| `SIGNING_PASSWORD` | Passphrase for that key |

[Publish the corresponding public key](https://central.sonatype.org/publish/requirements/gpg/)
so Maven Central can verify the signatures. Keep the private key and token out of Git.

### Each release

1. Review the commit to release and choose an unused version. For a breaking change before 1.0, increment the minor version.
2. Push a tag in the form `vMAJOR.MINOR.PATCH` pointing at that commit. The workflow rejects commits that are not on `main`.
3. Monitor the **Release** workflow. It runs the unit and live integration suites, signs and publishes the library, sources, Dokka documentation and metadata, then creates a GitHub Release with generated notes.
4. Verify the version in [Maven Central](https://central.sonatype.com/artifact/org.canterburyairpatrol/smm-client-jvm).

If publication times out, check the Central Portal deployment before retrying.
Published versions are immutable. If only the GitHub Release failed, rerun
just that job.

## License

Copyright (C) 2026 Scott Parlane

This library is free software. You can redistribute it and modify it under the terms of the GNU Lesser General Public License as published by the Free Software Foundation, either version 2.1 of the License or (at your option) any later version. See [LICENSE](LICENSE).

SPDX-License-Identifier: LGPL-2.1-or-later

Applications under other licenses can use the library on the terms the LGPL sets out. The initial endpoint definitions came from the SMM Android client and are relicensed here by their author.
