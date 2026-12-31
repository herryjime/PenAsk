package com.screenask.provider

import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

class HttpClientPoolTest {

    @Test
    fun clientFor_reusesSameClientWhenConfigUnchanged_andRebuildsOnChange() {
        val pool = HttpClientPool()
        val first = pool.clientFor(timeoutSec = 60, rawProxy = "")
        val second = pool.clientFor(timeoutSec = 60, rawProxy = "   ")
        assertSame("相同超时与代理配置应直接复用同一 OkHttpClient 实例", first, second)
        assertSame("共享底层的 ConnectionPool 保证多轮长连接复用", first.connectionPool, second.connectionPool)

        val differentTimeout = pool.clientFor(timeoutSec = 90, rawProxy = "")
        assertNotSame("超时时间变化后应重建客户端", first, differentTimeout)
        assertSame("重建后的客户端仍应共享同一个 ConnectionPool", first.connectionPool, differentTimeout.connectionPool)

        val withProxy = pool.clientFor(timeoutSec = 90, rawProxy = "http://127.0.0.1:7890/")
        assertNotSame("配置代理后应重建客户端", differentTimeout, withProxy)
        assertEquals("127.0.0.1", (withProxy.proxy?.address() as? java.net.InetSocketAddress)?.hostString)
        assertEquals(7890, (withProxy.proxy?.address() as? java.net.InetSocketAddress)?.port)
    }

    @Test
    fun prewarmDns_respectsTtlCooldownAndParsesUrls() = runTest {
        var now = 1_000L
        val lookupCount = AtomicInteger(0)
        val fakeDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                lookupCount.incrementAndGet()
                return listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
            }
        }
        val pool = HttpClientPool(dns = fakeDns, clockMs = { now })

        pool.prewarmDns("https://api.deepseek.com/v1")
        pool.prewarmDns("https://api.deepseek.com/chat/completions")
        assertEquals("90 秒 TTL 冷却期内同域名不应重复触发 DNS 解析", 1, lookupCount.get())

        now += 95_000L
        pool.prewarmDns("https://api.deepseek.com/v1")
        assertEquals("超过 90 秒冷却期后应允许再次预热 DNS", 2, lookupCount.get())

        pool.prewarmDns("   ")
        assertEquals("空白地址应安全忽略", 2, lookupCount.get())
    }

    @Test
    fun parseHttpProxy_andExtractHost_handleEdgeCases() {
        assertNull(HttpClientPool.parseHttpProxy(""))
        assertNull(HttpClientPool.parseHttpProxy("invalid-no-port"))
        assertNull(HttpClientPool.parseHttpProxy("127.0.0.1:99999"))
        assertEquals("generativelanguage.googleapis.com", HttpClientPool.extractHost("https://generativelanguage.googleapis.com/v1beta"))
        assertEquals("192.168.1.10", HttpClientPool.extractHost("http://192.168.1.10:11434/v1"))
        assertNull(HttpClientPool.extractHost(""))
    }
}
