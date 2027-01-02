package org.canterburyairpatrol.smm

import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.java.net.cookiejar.JavaNetCookieJar
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.net.CookieManager

/**
 * One SMM server and session or device token.
 *
 * Close the client when it is no longer needed. Idle connection threads can otherwise keep a JVM
 * running for about a minute. Calls already in progress are allowed to finish.
 */
class SmmClient private constructor(private val service: Service, private val owned: OkHttpClient?) : AutoCloseable {
    val assets = AssetOperations(service)
    val missions = MissionOperations(service)
    val searches = SearchOperations(service)
    val timeline = TimelineOperations(service)
    val maps = MissionMaps(service)

    companion object {
        /** Loopback names, and the Android emulator's alias for its host computer. */
        private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "::1", "10.0.2.2")

        private fun service(url: String, cookies: CookieManager?, token: String?, base: OkHttpClient): Service {
            val root = url.toHttpUrl()
            require(root.isHttps || root.host in LOCAL_HOSTS) { "Use HTTPS, except for a server on this computer" }
            require(root.username.isEmpty() && root.password.isEmpty() && root.query == null && root.fragment == null)
            val http = base.newBuilder()
                .followRedirects(false)
                .cookieJar(if (cookies != null) JavaNetCookieJar(cookies) else CookieJar.NO_COOKIES)
            http.addInterceptor { chain ->
                val original = chain.request()
                val builder = original.newBuilder()
                if (original.header("Accept") == null && !original.url.encodedPath.endsWith("/accounts/login/")) {
                    builder.header("Accept", "application/json")
                }
                if (token != null) {
                    builder.header("Authorization", "Bearer $token")
                } else if (original.method in setOf("POST", "DELETE", "PATCH")) {
                    val csrf = cookies!!.cookieStore.get(original.url.toUri()).firstOrNull { it.name == "csrftoken" }
                        ?: throw IOException("Missing SMM CSRF cookie")
                    builder.header("X-CSRFToken", csrf.value)
                    builder.header("Referer", original.url.toString())
                }
                chain.proceed(builder.build())
            }
            // A server may close an idle connection just before it is reused. Repeating a read is
            // harmless, but a write may already have been carried out.
            val reads = http.build()
            val writes = http.retryOnConnectionFailure(false).build()
            return Retrofit.Builder()
                .baseUrl(root.toString().trimEnd('/') + "/")
                .callFactory { (if (it.method == "GET") reads else writes).newCall(it) }
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build().create(Service::class.java)
        }

        private fun release(http: OkHttpClient) {
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }

        /**
         * Supply [http] to set timeouts, trust a private certificate authority or share connections.
         * The caller remains responsible for closing it. Its cookies are not used, redirects are never
         * followed and requests that change data are never retried.
         */
        @JvmStatic
        @JvmOverloads
        fun withToken(url: String, token: String, http: OkHttpClient? = null): SmmClient {
            require(token.isNotBlank() && token.all { it.code in 33..126 }) { "Expected a raw SMM token" }
            val base = http ?: OkHttpClient()
            return SmmClient(service(url, null, token, base), base.takeIf { http == null })
        }

        /** See [withToken] for the use of [http]. */
        @JvmSynthetic
        suspend fun login(url: String, username: String, password: String, http: OkHttpClient? = null): SmmClient {
            val base = http ?: OkHttpClient()
            val owned = base.takeIf { http == null }
            var client: SmmClient? = null
            try {
                return SmmClient(signIn(url, username, password, base), owned).also { client = it }
            } finally {
                if (client == null) owned?.let(::release)
            }
        }

        private suspend fun signIn(url: String, username: String, password: String, http: OkHttpClient) = request {
            val cookies = CookieManager()
            val service = service(url, cookies, null, http)
            service.loginPage()
            val initialSession = cookies.cookieStore.cookies.firstOrNull { it.name == "sessionid" }?.value
            val response = service.login(username, password)
            if (response.code() >= 400) throw response.failure()
            response.errorBody()?.close()
            val session = cookies.cookieStore.cookies.firstOrNull { it.name == "sessionid" }?.value
            if (response.code() != 302 || session.isNullOrBlank() || session == initialSession) {
                throw LoginException()
            }
            service
        }

        @JvmStatic
        @JvmOverloads
        fun loginAsync(url: String, username: String, password: String, http: OkHttpClient? = null) =
            asyncCall { login(url, username, password, http) }
    }

    /** Release threads and idle connections, unless the caller supplied the HTTP client. */
    override fun close() {
        owned?.let(::release)
    }

    @JvmSynthetic
    suspend fun tokenInfo() = request { service.tokenInfo() }

    fun tokenInfoAsync() = asyncCall { tokenInfo() }
}
