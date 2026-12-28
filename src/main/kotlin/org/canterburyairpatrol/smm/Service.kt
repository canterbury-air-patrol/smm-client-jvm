package org.canterburyairpatrol.smm

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.*

internal data class Assets(val assets: List<Asset>?)
internal data class Missions(val missions: List<Mission>?)

internal interface Service {
    @GET("accounts/login/")
    suspend fun loginPage()

    @FormUrlEncoded
    @POST("accounts/login/")
    suspend fun login(@Field("login") username: String, @Field("password") password: String): Response<Unit>

    @GET("tokens/current/")
    suspend fun tokenInfo(): TokenInfo

    @GET("assets/")
    suspend fun assets(): Assets

    @GET("assets/{id}/")
    suspend fun asset(@Path("id") id: Long): AssetDetails

    @GET("assets/{id}/mission/")
    suspend fun assetMission(@Path("id") id: Long): AssetMission

    @GET("mission/list/?only=active")
    suspend fun activeMissions(): Missions

    @FormUrlEncoded
    @POST("data/assets/{id}/position/add/")
    suspend fun reportAssetPosition(@Path("id") id: Long, @FieldMap fields: Map<String, String>): ResponseBody

    @FormUrlEncoded
    @POST("mission/{id}/data/user/{user}/position/add/")
    suspend fun reportUserPosition(
        @Path("id") id: Long,
        @Path("user") user: String,
        @FieldMap fields: Map<String, String>,
    )
}
