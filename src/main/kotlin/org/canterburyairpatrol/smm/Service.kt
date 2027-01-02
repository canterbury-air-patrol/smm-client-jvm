package org.canterburyairpatrol.smm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import okhttp3.MultipartBody
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Response
import retrofit2.http.*

@Serializable
internal data class Assets(@Serializable(with = PartialListSerializer::class) val assets: PartialList<Asset>)

@Serializable
internal data class Missions(@Serializable(with = PartialListSerializer::class) val missions: PartialList<Mission>)

@Serializable
internal data class AssetTypes(@SerialName("asset_types") val types: List<AssetType>)

@Serializable
internal data class MissionAssets(@Serializable(with = PartialListSerializer::class) val assets: PartialList<MissionAsset>)

@Serializable
internal data class MissionStatusValues(val values: List<MissionAssetStatusValue>)

@Serializable
internal data class StatusValues(val values: List<AssetStatusValue>)

internal interface Service {
    @GET("accounts/login/")
    suspend fun loginPage()

    @FormUrlEncoded
    @POST("accounts/login/")
    suspend fun login(@Field("username") username: String, @Field("password") password: String): Response<Unit>

    @POST("accounts/logout/")
    suspend fun logout(): Response<Unit>

    @GET("tokens/current/")
    suspend fun tokenInfo(): TokenInfo

    @GET("assets/")
    suspend fun assets(): Assets

    @GET("assets/{id}/")
    suspend fun asset(@Path("id") id: Long): AssetDetails

    @GET("assets/status/values/")
    suspend fun assetStatusValues(): StatusValues

    @GET("assets/{id}/status/")
    suspend fun assetStatus(@Path("id") id: Long): JsonObject

    @FormUrlEncoded
    @POST("assets/{id}/status/")
    suspend fun setAssetStatus(@Path("id") id: Long, @Field("value_id") valueId: Long, @Field("notes") notes: String)

    @GET("assets/{id}/command/")
    suspend fun assetCommand(@Path("id") id: Long): JsonObject

    @FormUrlEncoded
    @POST("assets/{id}/command/")
    suspend fun respondToAssetCommand(
        @Path("id") assetId: Long,
        @Field("command_id") commandId: Long,
        @Field("type") type: String,
        @Field("message") message: String,
    ): JsonObject

    @GET("mission/{id}/assets/command/set/")
    suspend fun assetCommandOptions(@Path("id") missionId: Long): AssetCommandOptions

    @GET("mission/{id}/assets/{asset}/status/")
    suspend fun missionAssetStatus(
        @Path("id") missionId: Long, @Path("asset") assetId: Long,
    ): Response<ResponseBody>

    @GET("assets/{id}/mission/")
    suspend fun assetMission(@Path("id") id: Long): AssetMission

    @GET("assets/assettypes/")
    suspend fun assetTypes(): AssetTypes

    @FormUrlEncoded
    @POST("mission/new/")
    suspend fun createMission(
        @Field("mission_name") name: String, @Field("mission_description") description: String,
    ): Response<ResponseBody>

    @GET("mission/{id}/details/")
    suspend fun missionDetails(@Path("id") id: Long): MissionDetails

    @POST("mission/{id}/close/")
    suspend fun closeMission(@Path("id") id: Long): Response<Unit>

    @FormUrlEncoded
    @POST("mission/{id}/users/")
    suspend fun addMissionMember(@Path("id") id: Long, @Field("user") userId: Long): Response<Unit>

    @FormUrlEncoded
    @POST("mission/{id}/organizations/")
    suspend fun addMissionOrganization(@Path("id") id: Long, @Field("organization") organizationId: Long): Response<Unit>

    @PATCH("mission/{id}/users/{user}/")
    suspend fun setMemberPermission(
        @Path("id") id: Long, @Path("user") userId: Long, @Body change: Map<String, Boolean>,
    )

    @FormUrlEncoded
    @POST("mission/{id}/organizations/{org}/")
    suspend fun setOrganizationPermission(
        @Path("id") id: Long, @Path("org") organizationId: Long, @FieldMap change: Map<String, String>,
    ): Response<Unit>

    @GET("mission/list/")
    suspend fun missions(@Query("only") only: String): Missions

    @GET("mission/{id}/assets/")
    suspend fun missionAssets(@Path("id") id: Long, @Query("include_removed") includeRemoved: Boolean): MissionAssets

    @FormUrlEncoded
    @POST("mission/{id}/assets/")
    suspend fun addMissionAsset(@Path("id") id: Long, @Field("asset") assetId: Long): Response<Unit>

    @DELETE("mission/{id}/assets/{asset}/")
    suspend fun removeMissionAsset(@Path("id") id: Long, @Path("asset") assetId: Long)

    @GET("mission/asset/status/values/")
    suspend fun missionAssetStatusValues(): MissionStatusValues

    @FormUrlEncoded
    @POST("mission/{id}/assets/{asset}/status/")
    suspend fun setMissionAssetStatus(
        @Path("id") id: Long,
        @Path("asset") assetId: Long,
        @Field("value_id") valueId: Long,
        @Field("notes") notes: String,
    )

    @FormUrlEncoded
    @POST("mission/{id}/assets/command/set/")
    suspend fun setAssetCommand(
        @Path("id") id: Long,
        @Field("asset") assetId: Long,
        @Field("command") command: String,
        @Field("reason") reason: String,
        @Field("latitude") latitude: Double?,
        @Field("longitude") longitude: Double?,
    )

    @FormUrlEncoded
    @POST("data/assets/{id}/position/add/")
    suspend fun reportAssetPosition(@Path("id") id: Long, @FieldMap fields: Map<String, String>): Response<ResponseBody>

    @FormUrlEncoded
    @POST("mission/{id}/data/user/{user}/position/add/")
    suspend fun reportUserPosition(
        @Path("id") id: Long,
        @Path("user") user: String,
        @FieldMap fields: Map<String, String>,
    )

    @FormUrlEncoded
    @POST("search/find/closest/")
    suspend fun nextSearch(
        @Field("asset_id") assetId: Long,
        @Field("latitude") latitude: Double,
        @Field("longitude") longitude: Double,
    ): Response<ResponseBody>

    @GET("search/{pattern}/")
    suspend fun previewSearch(
        @Path("pattern", encoded = true) pattern: String, @QueryMap fields: Map<String, String>,
    ): ResponseBody

    @FormUrlEncoded
    @POST("search/{pattern}/")
    suspend fun createSearch(
        @Path("pattern", encoded = true) pattern: String,
        @FieldMap fields: Map<String, String>,
        @Header("Idempotency-Key") idempotencyKey: String?,
    ): Response<ResponseBody>

    @DELETE("search/{id}/queue/")
    suspend fun unqueueSearch(@Path("id") id: Long)

    @FormUrlEncoded
    @POST("search/{id}/abandon/")
    suspend fun abandonSearch(@Path("id") id: Long, @Field("reason") reason: String)

    @DELETE("search/{id}/")
    suspend fun deleteSearch(@Path("id") id: Long)

    @GET("search/{id}/")
    suspend fun search(@Path("id") id: Long): ResponseBody

    @FormUrlEncoded
    @POST("search/{id}/queue/")
    suspend fun queueSearch(@Path("id") id: Long, @Field("asset") assetId: Long?)

    @FormUrlEncoded
    @POST("search/{id}/begin/")
    suspend fun beginSearch(@Path("id") id: Long, @Field("asset_id") assetId: Long): Response<ResponseBody>

    @FormUrlEncoded
    @POST("search/{id}/finished/")
    suspend fun finishSearch(@Path("id") id: Long, @Field("asset_id") assetId: Long)

    @GET("mission/{id}/{layer}/")
    suspend fun mapLayer(@Path("id") id: Long, @Path("layer", encoded = true) layer: String): ResponseBody

    @GET("data/usergeo/{id}/")
    suspend fun mapFeature(@Path("id") id: Long): ResponseBody

    @GET("mission/{id}/data/assets/{asset}/position/history/")
    suspend fun assetHistory(
        @Path("id") id: Long, @Path("asset") assetId: Long, @Query("from") from: String?,
    ): ResponseBody

    @GET("mission/{id}/data/user/{user}/position/history/")
    suspend fun userHistory(
        @Path("id") id: Long, @Path("user") username: String, @Query("from") from: String?,
    ): ResponseBody

    @FormUrlEncoded
    @POST("mission/{id}/data/{kind}/create/")
    suspend fun createFeature(
        @Path("id") id: Long, @Path("kind") kind: String, @FieldMap fields: Map<String, String>,
    ): Response<ResponseBody>

    @FormUrlEncoded
    @POST("data/{kind}/{id}/replace/")
    suspend fun replaceFeature(
        @Path("id") id: Long, @Path("kind") kind: String, @FieldMap fields: Map<String, String>,
    ): Response<ResponseBody>

    @DELETE("data/usergeo/{id}/")
    suspend fun deleteFeature(@Path("id") id: Long)

    @Multipart
    @POST("mission/{id}/image/upload/")
    suspend fun uploadImage(
        @Path("id") missionId: Long, @Part parts: List<MultipartBody.Part>,
    ): Response<Unit>

    @Streaming
    @Headers("Accept: image/*")
    @GET("image/{id}/{size}/")
    fun image(@Path("id") id: Long, @Path("size") size: String): Call<ResponseBody>

    @PATCH("image/{id}/priority/")
    suspend fun setImagePriority(@Path("id") id: Long, @Body body: Map<String, Boolean>)

    @GET("mission/{id}/timeline/")
    suspend fun missionTimeline(@Path("id") id: Long, @QueryMap filters: Map<String, String>): MissionTimeline

    @FormUrlEncoded
    @POST("mission/{id}/timeline/")
    suspend fun addTimelineEntry(
        @Path("id") id: Long, @Field("message") message: String,
        @Field("url") url: String?, @Field("timestamp") timestamp: String?,
    ): Response<ResponseBody>

    @PATCH("mission/{id}/timeline/{entry}/")
    suspend fun updateTimelineEntry(
        @Path("id") id: Long, @Path("entry") entryId: Long, @Body fields: Map<String, String>,
    ): JsonObject

    @DELETE("mission/{id}/timeline/{entry}/")
    suspend fun deleteTimelineEntry(@Path("id") id: Long, @Path("entry") entryId: Long)
}
