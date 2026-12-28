package org.canterburyairpatrol.smm

import com.google.gson.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.future
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.java.net.cookiejar.JavaNetCookieJar
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.net.CookieManager

class SmmHttpException(val status: Int) : IOException("SMM returned HTTP $status")
class LoginException : IOException("SMM login did not establish a session")
class InvalidResponseException(message: String, cause: Throwable? = null) : IOException(message, cause)

private suspend fun <T> request(block: suspend () -> T): T = try {
    block()
} catch (e: HttpException) {
    throw SmmHttpException(e.code())
} catch (e: JsonParseException) {
    throw InvalidResponseException("Invalid SMM JSON", e)
}

// SMM uses an empty object when there is no pending command.
private val commandGson = Gson()
private val gson = GsonBuilder().registerTypeAdapter(
    AssetCommand::class.java,
    JsonDeserializer<AssetCommand> { json, _, _ ->
        if (!json.isJsonObject) throw JsonParseException("Expected a command object")
        if (json.asJsonObject.size() == 0) null else {
            if (json.asJsonObject["action"]?.isJsonPrimitive != true) throw JsonParseException("Missing action")
            commandGson.fromJson(json, AssetCommand::class.java)
        }
    },
).create()

private fun <T> asyncCall(block: suspend () -> T) =
    CoroutineScope(Dispatchers.Default).future { block() }

class SmmClient private constructor(private val service: Service) {
    companion object {
        private fun service(url: String, cookies: CookieManager?, token: String?): Service {
            val base = url.toHttpUrl()
            require(base.isHttps || base.host == "127.0.0.1") { "Use HTTPS or loopback for tests" }
            require(base.username.isEmpty() && base.password.isEmpty() && base.query == null && base.fragment == null)
            val http = OkHttpClient.Builder()
                .followRedirects(false)
                .retryOnConnectionFailure(false)
            if (cookies != null) http.cookieJar(JavaNetCookieJar(cookies))
            http.addInterceptor { chain ->
                val original = chain.request()
                val builder = original.newBuilder()
                if (!original.url.encodedPath.endsWith("/accounts/login/")) {
                    builder.header("Accept", "application/json")
                }
                if (token != null) {
                    builder.header("Authorization", "Bearer $token")
                } else if (original.method == "POST") {
                    val csrf = cookies!!.cookieStore.get(original.url.toUri()).firstOrNull { it.name == "csrftoken" }
                        ?: throw IOException("Missing SMM CSRF cookie")
                    builder.header("X-CSRFToken", csrf.value)
                    builder.header("Referer", original.url.toString())
                }
                chain.proceed(builder.build())
            }
            return Retrofit.Builder()
                .baseUrl(base.toString().trimEnd('/') + "/")
                .client(http.build())
                .addConverterFactory(GsonConverterFactory.create(gson))
                .build().create(Service::class.java)
        }

        @JvmStatic
        fun withToken(url: String, token: String): SmmClient {
            require(token.isNotBlank() && token.all { it.code in 33..126 }) { "Expected a raw SMM token" }
            return SmmClient(service(url, null, token))
        }

        @JvmSynthetic
        suspend fun login(url: String, username: String, password: String): SmmClient = request {
            val cookies = CookieManager()
            val service = service(url, cookies, null)
            service.loginPage()
            val initialSession = cookies.cookieStore.cookies.firstOrNull { it.name == "sessionid" }?.value
            val response = service.login(username, password)
            response.errorBody()?.close()
            if (response.code() >= 400) throw SmmHttpException(response.code())
            val session = cookies.cookieStore.cookies.firstOrNull { it.name == "sessionid" }?.value
            if (response.code() != 302 || session.isNullOrBlank() || session == initialSession) {
                throw LoginException()
            }
            SmmClient(service)
        }

        @JvmStatic
        fun loginAsync(url: String, username: String, password: String) =
            asyncCall { login(url, username, password) }
    }

    @JvmSynthetic
    suspend fun tokenInfo() = request { service.tokenInfo() }

    @JvmSynthetic
    suspend fun assets() = request { service.assets().assets ?: throw InvalidResponseException("Missing assets") }

    @JvmSynthetic
    suspend fun asset(id: Long) = request { service.asset(id) }

    @JvmSynthetic
    suspend fun assetMission(id: Long) = request { service.assetMission(id) }

    @JvmSynthetic
    suspend fun activeMissions() = request {
        service.activeMissions().missions ?: throw InvalidResponseException("Missing missions")
    }

    @JvmSynthetic
    suspend fun reportAssetPosition(id: Long, position: Position): AssetCommand? = request {
        val body = service.reportAssetPosition(id, position.fields()).use { it.string().trim() }
        when (body) {
            "Continue" -> null
            "", "null" -> throw InvalidResponseException("Missing position response")
            else -> gson.fromJson(body, AssetCommand::class.java)
        }
    }

    @JvmSynthetic
    suspend fun reportUserPosition(missionId: Long, username: String, position: Position) = request {
        service.reportUserPosition(missionId, username, position.fields())
    }

    fun tokenInfoAsync() = asyncCall { tokenInfo() }
    fun assetsAsync() = asyncCall { assets() }
    fun assetAsync(id: Long) = asyncCall { asset(id) }
    fun assetMissionAsync(id: Long) = asyncCall { assetMission(id) }
    fun activeMissionsAsync() = asyncCall { activeMissions() }
    fun reportAssetPositionAsync(id: Long, position: Position) = asyncCall { reportAssetPosition(id, position) }
    fun reportUserPositionAsync(missionId: Long, username: String, position: Position) =
        asyncCall { reportUserPosition(missionId, username, position) }.thenAccept { }
}
