package com.gms.installer.data.net

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

object HttpClientFactory {
    private val pool = ConnectionPool(8, 5, TimeUnit.MINUTES)
    private val dispatcher = Dispatcher().apply {
        maxRequests = 32
        maxRequestsPerHost = 12
    }

    fun createMetadataClient(proxy: Proxy? = null): OkHttpClient = create(proxy, 12, 18, 15)

    fun createDownloadClient(proxy: Proxy? = null): OkHttpClient = create(proxy, 20, 45, 30)

    fun parseProxy(value: String?): Proxy? {
        val address = value?.trim().orEmpty()
        if (address.isEmpty()) return null
        val separator = address.lastIndexOf(':')
        require(separator in 1 until address.lastIndex) { "代理格式应为 host:port" }
        val host = address.substring(0, separator).removeSurrounding("[", "]")
        require(host.isNotBlank() && host.none { it.isWhitespace() || it in "/@[]?#" }) {
            "代理主机无效"
        }
        val port = address.substring(separator + 1).toIntOrNull()?.takeIf { it in 1..65535 }
            ?: throw IllegalArgumentException("代理端口无效")
        return Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port))
    }

    private fun create(proxy: Proxy?, connect: Long, read: Long, write: Long) = OkHttpClient.Builder()
        .connectionPool(pool)
        .dispatcher(dispatcher)
        .proxy(proxy)
        .connectTimeout(connect, TimeUnit.SECONDS)
        .readTimeout(read, TimeUnit.SECONDS)
        .writeTimeout(write, TimeUnit.SECONDS)
        .build()
}
