package com.laughing.musicplayer.integrations

import com.laughing.musicplayer.core.model.ProxyConfig
import com.laughing.musicplayer.core.model.ProxyType
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.data.local.SettingsDataStore
import com.laughing.musicplayer.data.youtube.YouTubeSessionCookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

class NetworkProxyManager(
    private val settingsDataStore: SettingsDataStore,
    private val youTubeCookieManager: YouTubeSessionCookieManager,
    private val logger: ActivityLogger
) {
    private val clientLock = Any()

    @Volatile
    private var cachedConfig: ProxyConfig = ProxyConfig()

    @Volatile
    private var cachedClient: OkHttpClient? = null

    @Volatile
    private var cachedStreamClient: OkHttpClient? = null

    @Volatile
    private var currentSocksAuthenticator: java.net.Authenticator? = null

    @Volatile
    internal var streamHttpClientForTesting: OkHttpClient? = null

    fun getHttpClient(): OkHttpClient = cachedClient ?: synchronized(clientLock) {
        cachedClient ?: run {
            applySocksAuthenticator(cachedConfig)
            buildClient(cachedConfig).also { cachedClient = it }
        }
    }

    fun getStreamHttpClient(): OkHttpClient =
        streamHttpClientForTesting ?: cachedStreamClient ?: synchronized(clientLock) {
            streamHttpClientForTesting ?: cachedStreamClient ?: run {
                applySocksAuthenticator(cachedConfig)
                buildStreamClient(cachedConfig).also { cachedStreamClient = it }
            }
        }

    suspend fun warmUp() = withContext(Dispatchers.IO) {
        refreshHttpClient()
        getStreamHttpClient()
    }

    fun getYouTubeCookieHeader(url: String): String? = youTubeCookieManager.getCookieHeaderForUrl(url)

    suspend fun refreshHttpClient(): OkHttpClient {
        val config = settingsDataStore.preferencesFlow.first().proxyConfig
        synchronized(clientLock) {
            if (config != cachedConfig || cachedClient == null || cachedStreamClient == null) {
                swapClientsLocked(config)
            }
        }
        return getHttpClient()
    }

    fun rebuildClients() {
        synchronized(clientLock) {
            swapClientsLocked(cachedConfig)
        }
    }

    private fun swapClientsLocked(config: ProxyConfig) {
        val oldClient = cachedClient
        val oldStreamClient = cachedStreamClient
        cachedConfig = config
        applySocksAuthenticator(config)
        cachedClient = buildClient(config)
        cachedStreamClient = buildStreamClient(config)
        runCatching { oldClient?.connectionPool?.evictAll() }
        runCatching { oldStreamClient?.connectionPool?.evictAll() }
    }

    private fun applySocksAuthenticator(config: ProxyConfig) {
        val needsSocksAuth = config.type == ProxyType.SOCKS5 &&
            config.host.isNotBlank() &&
            config.port in 1..65535 &&
            config.username.isNotBlank()
        if (needsSocksAuth) {
            val auth = createScopedSocksAuthenticator(config)
            currentSocksAuthenticator = auth
            java.net.Authenticator.setDefault(auth)
        } else if (currentSocksAuthenticator != null) {
            currentSocksAuthenticator = null
            java.net.Authenticator.setDefault(null)
        }
    }

    internal fun getInstalledSocksAuthenticatorForTesting(): java.net.Authenticator? =
        currentSocksAuthenticator

    fun buildClient(config: ProxyConfig): OkHttpClient = buildConfiguredClient(
        config = config,
        connectTimeoutSec = 6,
        readTimeoutSec = 8,
        writeTimeoutSec = 8,
        callTimeoutSec = 8
    )

    fun buildStreamClient(config: ProxyConfig): OkHttpClient = buildConfiguredClient(
        config = config,
        connectTimeoutSec = 6,
        readTimeoutSec = 8,
        writeTimeoutSec = 8,
        callTimeoutSec = 0
    )

    private fun buildConfiguredClient(
        config: ProxyConfig,
        connectTimeoutSec: Long,
        readTimeoutSec: Long,
        writeTimeoutSec: Long,
        callTimeoutSec: Long
    ): OkHttpClient {
        val youTubeCookieInterceptor = Interceptor { chain ->
            val original = chain.request()
            val urlStr = original.url.toString()
            val ytCookie = youTubeCookieManager.getCookieHeaderForUrl(urlStr)
            if (ytCookie.isNullOrBlank()) {
                chain.proceed(original)
            } else {
                val reqBuilder = original.newBuilder()
                val existingCookie = original.header("Cookie")
                val combinedCookie = if (existingCookie.isNullOrBlank()) {
                    ytCookie
                } else {
                    YouTubeSessionCookieManager.parseAndMergeCookies(existingCookie, ytCookie)
                        .entries.joinToString("; ") { "${it.key}=${it.value}" }
                }
                reqBuilder.header("Cookie", combinedCookie)
                if (original.header("User-Agent").isNullOrBlank()) {
                    reqBuilder.header("User-Agent", YouTubeSessionCookieManager.DEFAULT_USER_AGENT)
                }
                chain.proceed(reqBuilder.build())
            }
        }

        val builder = OkHttpClient.Builder()
            .addInterceptor(youTubeCookieInterceptor)
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSec, TimeUnit.SECONDS)
            .callTimeout(callTimeoutSec, TimeUnit.SECONDS)

        if (config.type != ProxyType.NONE && config.host.isNotBlank() && config.port in 1..65535) {
            val javaType = when (config.type) {
                ProxyType.HTTP -> Proxy.Type.HTTP
                ProxyType.SOCKS5 -> Proxy.Type.SOCKS
                ProxyType.NONE -> Proxy.Type.DIRECT
            }
            builder.proxy(Proxy(javaType, InetSocketAddress(config.host.trim(), config.port)))
            if (config.type == ProxyType.HTTP && config.username.isNotBlank()) {
                builder.proxyAuthenticator(buildHttpProxyAuthenticator(config.username, config.password))
            }
        }
        return builder.build()
    }

    suspend fun testProxyConnection(config: ProxyConfig): Result<Long> = withContext(Dispatchers.IO) {
        val previousConfig = cachedConfig
        runCatching {
            synchronized(clientLock) {
                applySocksAuthenticator(config)
            }
            val client = buildStreamClient(config)
            val start = System.currentTimeMillis()
            val req = Request.Builder()
                .url("https://lrclib.net/api/get?track_name=test&artist_name=test")
                .head()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 404) {
                    throw IllegalStateException("HTTP ${resp.code}")
                }
            }
            val elapsed = System.currentTimeMillis() - start
            logger.log("PROXY", "INFO", "Kiểm tra Proxy ${config.type.name} thành công (${elapsed}ms)")
            elapsed
        }.onFailure { err ->
            logger.log("PROXY", "ERROR", "Kiểm tra Proxy thất bại: ${err.message}")
        }.also {
            synchronized(clientLock) {
                applySocksAuthenticator(previousConfig)
            }
        }
    }

    companion object {
        private const val MAX_PROXY_AUTH_ATTEMPTS = 2

        internal fun buildHttpProxyAuthenticator(username: String, password: String): Authenticator {
            val credential = Credentials.basic(username, password)
            return Authenticator { _, response ->
                if (responseCount(response) >= MAX_PROXY_AUTH_ATTEMPTS) {
                    return@Authenticator null
                }
                if (response.request.header("Proxy-Authorization") == credential) {
                    return@Authenticator null
                }
                response.request.newBuilder()
                    .header("Proxy-Authorization", credential)
                    .build()
            }
        }

        private fun responseCount(response: okhttp3.Response): Int {
            var count = 1
            var prior = response.priorResponse
            while (prior != null) {
                count++
                prior = prior.priorResponse
            }
            return count
        }

        internal fun createScopedSocksAuthenticator(config: ProxyConfig): java.net.Authenticator {
            val expectedHost = config.host.trim()
            val expectedPort = config.port
            val username = config.username
            val passwordChars = config.password.toCharArray()
            return object : java.net.Authenticator() {
                override fun getPasswordAuthentication(): java.net.PasswordAuthentication? {
                    if (requestorType != RequestorType.PROXY) return null
                    val reqHost = requestingHost?.trim()
                    val hostMatches = reqHost.equals(expectedHost, ignoreCase = true) ||
                        requestingSite?.hostName.equals(expectedHost, ignoreCase = true)
                    if (!hostMatches || requestingPort != expectedPort) return null
                    return java.net.PasswordAuthentication(username, passwordChars.copyOf())
                }
            }
        }
    }
}
