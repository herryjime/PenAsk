package com.screenask.provider

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** OkHttp 客户端配置键：超时或代理未变时复用同一实例，保留 HTTP/2 与 TLS 连接池 */
data class HttpClientConfig(
    val timeoutSec: Long,
    val httpProxyRaw: String
)

/**
 * 轻量网络客户端复用池与 DNS 预热器：
 * 1. 按 (timeoutSec, httpProxy) 缓存配置好的 OkHttpClient，避免每轮对话重建客户端；
 * 2. 强制共享同一个 ConnectionPool 与 Dispatcher，确保多轮追问复用长连接；
 * 3. 弹出提问卡片时可静默预解析目标域名 DNS（零 API 流量、零计费），降低首字等待延迟。
 */
class HttpClientPool(
    private val baseClient: OkHttpClient = createDefaultBaseClient(),
    private val dns: Dns = Ipv4FirstDns,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()

    @Volatile
    private var cachedConfig: HttpClientConfig? = null

    @Volatile
    private var cachedClient: OkHttpClient? = null

    private val dnsPrewarmTimestamps = ConcurrentHashMap<String, Long>()

    fun clientFor(timeoutSec: Int, rawProxy: String): OkHttpClient {
        val normalized = HttpClientConfig(
            timeoutSec = timeoutSec.toLong().coerceIn(MIN_TIMEOUT_SEC, MAX_TIMEOUT_SEC),
            httpProxyRaw = rawProxy.trim()
        )
        if (cachedConfig == normalized) {
            cachedClient?.let { return it }
        }
        return synchronized(lock) {
            if (cachedConfig == normalized) {
                cachedClient?.let { return@synchronized it }
            }
            val built = baseClient.newBuilder()
                .connectTimeout(normalized.timeoutSec.coerceAtMost(20L), TimeUnit.SECONDS)
                .readTimeout(normalized.timeoutSec, TimeUnit.SECONDS)
                .writeTimeout(normalized.timeoutSec, TimeUnit.SECONDS)
                .dns(dns)
                .apply {
                    val parsedProxy = parseHttpProxy(normalized.httpProxyRaw)
                    if (parsedProxy != null) {
                        proxy(parsedProxy)
                    } else {
                        proxy(null)
                    }
                }
                .build()
            cachedConfig = normalized
            cachedClient = built
            built
        }
    }

    /**
     * 在用户看题/输入问题的空窗期提前做一次静默 DNS 解析（带 90 秒冷却），
     * 不发任何 HTTP 请求、不消耗 API 额度。
     */
    suspend fun prewarmDns(rawBaseUrl: String) {
        val host = extractHost(rawBaseUrl) ?: return
        val now = clockMs()
        val last = dnsPrewarmTimestamps[host]
        if (last != null && now - last < DNS_PREWARM_TTL_MS) return
        dnsPrewarmTimestamps[host] = now
        withContext(Dispatchers.IO) {
            runCatching { dns.lookup(host) }
        }
    }

    /** 内存紧张或退后台时回收空闲连接，释放 Socket 与缓冲区内存 */
    fun evictIdleConnections() {
        runCatching { baseClient.connectionPool.evictAll() }
    }

    fun clearPrewarmHistory() {
        dnsPrewarmTimestamps.clear()
    }

    companion object {
        private const val MIN_TIMEOUT_SEC = 15L
        private const val MAX_TIMEOUT_SEC = 180L
        private const val DNS_PREWARM_TTL_MS = 90_000L

        fun createDefaultBaseClient(): OkHttpClient = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(5, 3, TimeUnit.MINUTES))
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        internal fun parseHttpProxy(raw: String): Proxy? {
            val cleaned = raw.trim()
                .removePrefix("http://")
                .removePrefix("https://")
                .trimEnd('/')
            val colon = cleaned.lastIndexOf(':')
            if (colon <= 0 || colon == cleaned.lastIndex) return null
            val host = cleaned.substring(0, colon).trim()
            val port = cleaned.substring(colon + 1).trim().toIntOrNull() ?: return null
            return if (host.isNotEmpty() && port in 1..65535) {
                Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port))
            } else {
                null
            }
        }

        internal fun extractHost(rawBaseUrl: String): String? {
            val trimmed = rawBaseUrl.trim()
            if (trimmed.isEmpty()) return null
            val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
            return withScheme.toHttpUrlOrNull()?.host?.takeIf { it.isNotBlank() }
        }

        object Ipv4FirstDns : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).sortedBy { if (it is Inet4Address) 0 else 1 }
        }
    }
}
