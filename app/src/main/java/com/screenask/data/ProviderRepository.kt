package com.screenask.data

import com.screenask.data.crypto.CryptoKeyStore
import com.screenask.data.db.ApiProtocol
import com.screenask.data.db.ModelEntity
import com.screenask.data.db.ProviderDao
import com.screenask.data.db.ProviderEntity
import com.screenask.data.db.ProviderWithModels
import com.screenask.data.prefs.SettingsDataStore
import com.screenask.provider.ChatDelta
import com.screenask.provider.ChatRequest
import com.screenask.provider.GeminiProvider
import com.screenask.provider.LlmException
import com.screenask.provider.LlmProvider
import com.screenask.provider.OpenAiCompatibleProvider
import com.screenask.provider.PresetModelSpec
import com.screenask.provider.RemoteModel
import com.screenask.provider.SseParser
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * 悬浮卡片下拉框中可直接选用的模型条目
 */
data class SelectableModelItem(
    val provider: ProviderEntity,
    val model: ModelEntity
)

/**
 * 供应商与模型业务仓库：
 * 统一封装 Room 持久化、Keystore 加解密、OkHttp 超时配置与 OpenAI / Gemini 协议工厂。
 */
class ProviderRepository(
    private val providerDao: ProviderDao,
    private val keyStore: CryptoKeyStore,
    private val settingsDataStore: SettingsDataStore,
    private val baseHttpClient: OkHttpClient
) {

    val providersWithModelsFlow: Flow<List<ProviderWithModels>> =
        providerDao.observeProvidersWithModels()

    fun maskStoredKey(encryptedKey: String): String {
        return CryptoKeyStore.maskKey(keyStore.decrypt(encryptedKey))
    }

    /**
     * 新增供应商（自动加密 API Key 并写入预置建议模型）
     */
    suspend fun createProvider(
        name: String,
        protocol: ApiProtocol,
        baseUrl: String,
        plainApiKey: String,
        customHeadersJson: String,
        initialModels: List<PresetModelSpec> = emptyList()
    ): Long {
        val encrypted = keyStore.encrypt(plainApiKey.trim())
        val currentCount = providerDao.countProviders()
        val providerId = providerDao.insertProvider(
            ProviderEntity(
                name = name.trim(),
                protocol = protocol.name,
                baseUrl = baseUrl.trim(),
                encryptedApiKey = encrypted,
                customHeadersJson = customHeadersJson.trim(),
                enabled = true,
                sortOrder = currentCount
            )
        )
        if (initialModels.isNotEmpty()) {
            val entities = initialModels.mapIndexed { idx, spec ->
                ModelEntity(
                    providerId = providerId,
                    displayName = spec.displayName,
                    modelId = spec.modelId,
                    supportsVision = spec.supportsVision,
                    enabled = true,
                    sortOrder = idx
                )
            }
            providerDao.insertModels(entities)
        }
        return providerId
    }

    /**
     * 更新供应商配置；当 [newPlainApiKey] 为 null 时保留原加密密钥不变
     */
    suspend fun updateProvider(
        existing: ProviderEntity,
        name: String,
        protocol: ApiProtocol,
        baseUrl: String,
        newPlainApiKey: String?,
        customHeadersJson: String,
        enabled: Boolean
    ) {
        val encryptedKey = if (newPlainApiKey != null) {
            keyStore.encrypt(newPlainApiKey.trim())
        } else {
            existing.encryptedApiKey
        }
        providerDao.updateProvider(
            existing.copy(
                name = name.trim(),
                protocol = protocol.name,
                baseUrl = baseUrl.trim(),
                encryptedApiKey = encryptedKey,
                customHeadersJson = customHeadersJson.trim(),
                enabled = enabled
            )
        )
    }

    suspend fun toggleProviderEnabled(provider: ProviderEntity, enabled: Boolean) {
        providerDao.updateProvider(provider.copy(enabled = enabled))
    }

    suspend fun deleteProvider(provider: ProviderEntity) {
        providerDao.deleteProvider(provider)
    }

    suspend fun saveModel(model: ModelEntity): Long {
        return if (model.id == 0L) {
            providerDao.insertModel(model)
        } else {
            providerDao.updateModel(model)
            model.id
        }
    }

    suspend fun deleteModel(model: ModelEntity) {
        providerDao.deleteModel(model)
    }

    suspend fun addRemoteModelsToProvider(providerId: Long, selected: List<RemoteModel>) {
        val existingIds = providerDao.getProvidersWithModelsOnce()
            .firstOrNull { it.provider.id == providerId }
            ?.models
            ?.map { it.modelId }
            ?.toSet()
            ?: emptySet()

        val toInsert = selected
            .filter { it.id !in existingIds }
            .mapIndexed { idx, remote ->
                ModelEntity(
                    providerId = providerId,
                    displayName = remote.displayName,
                    modelId = remote.id,
                    supportsVision = remote.supportsVisionHint,
                    enabled = true,
                    sortOrder = existingIds.size + idx
                )
            }
        if (toInsert.isNotEmpty()) {
            providerDao.insertModels(toInsert)
        }
    }

    /**
     * 拉取供应商远端可用模型列表（OpenAI /models 或 Gemini /v1beta/models）
     */
    suspend fun fetchRemoteModels(provider: ProviderEntity): List<RemoteModel> {
        val adapter = createLlmProvider(provider)
        return adapter.listModels()
    }

    /**
     * 实测指定模型连接与首字耗时（ms）
     */
    suspend fun testModelConnection(provider: ProviderEntity, modelId: String): Long {
        val adapter = createLlmProvider(provider)
        return adapter.testConnection(modelId)
    }

    /**
     * 按选定供应商与模型发起流式解题对话
     */
    suspend fun streamChat(
        provider: ProviderEntity,
        model: ModelEntity,
        request: ChatRequest
    ): Flow<ChatDelta> {
        val adapter = createLlmProvider(provider)
        return adapter.streamChat(request)
    }

    private suspend fun createLlmProvider(provider: ProviderEntity): LlmProvider {
        val settings = settingsDataStore.settingsFlow.first()
        val timeoutSec = settings.requestTimeoutSec.toLong().coerceIn(15L, 180L)
        val clientBuilder = baseHttpClient.newBuilder()
            .connectTimeout(timeoutSec.coerceAtMost(20L), TimeUnit.SECONDS)
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .writeTimeout(timeoutSec, TimeUnit.SECONDS)
            // 国内 Wi-Fi / 代理环境下优先尝试 IPv4，规避无效 IPv6 导致的 20-30s 连接卡顿
            .dns(Ipv4FirstDns)

        parseHttpProxy(settings.httpProxy)?.let { proxy ->
            clientBuilder.proxy(proxy)
        }

        val client = clientBuilder.build()

        val plainKey = keyStore.decrypt(provider.encryptedApiKey)
        val headers = SseParser.parseCustomHeaders(provider.customHeadersJson)

        return when (provider.apiProtocol) {
            ApiProtocol.OPENAI_COMPATIBLE -> OpenAiCompatibleProvider(
                client = client,
                rawBaseUrl = provider.baseUrl,
                apiKey = plainKey,
                customHeaders = headers
            )

            ApiProtocol.GEMINI_NATIVE -> GeminiProvider(
                client = client,
                rawBaseUrl = provider.baseUrl,
                apiKey = plainKey,
                customHeaders = headers
            )

            ApiProtocol.ANTHROPIC_NATIVE -> throw LlmException.ApiError(
                httpCode = -1,
                message = "Anthropic 原生协议将在 M2 里程碑接入，当前请先使用 OpenAI 兼容或 Google Gemini 原生协议",
                shouldPromptConfigEdit = true
            )
        }
    }

    private fun parseHttpProxy(raw: String): Proxy? {
        val cleaned = raw.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')
        if (cleaned.isEmpty()) return null
        val colonIdx = cleaned.lastIndexOf(':')
        if (colonIdx <= 0 || colonIdx == cleaned.lastIndex) return null
        val host = cleaned.substring(0, colonIdx).trim()
        val port = cleaned.substring(colonIdx + 1).trim().toIntOrNull() ?: return null
        if (host.isEmpty() || port !in 1..65535) return null
        return Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port))
    }

    private object Ipv4FirstDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            return Dns.SYSTEM.lookup(hostname).sortedBy { addr ->
                if (addr is Inet4Address) 0 else 1
            }
        }
    }
}
