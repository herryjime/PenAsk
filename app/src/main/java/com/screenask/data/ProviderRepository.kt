package com.screenask.data

import com.screenask.data.crypto.CryptoKeyStore
import com.screenask.data.db.*
import com.screenask.data.prefs.SettingsDataStore
import com.screenask.provider.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.*
import java.util.concurrent.TimeUnit

data class SelectableModelItem(val provider: ProviderEntity, val model: ModelEntity)

/** 供应商与模型业务仓库：统一封装 Room 持久化、Keystore 加解密、IPv4 优先 DNS/代理与协议工厂 */
class ProviderRepository(
    private val providerDao: ProviderDao,
    private val keyStore: CryptoKeyStore,
    private val settingsDataStore: SettingsDataStore,
    private val baseHttpClient: OkHttpClient
) {
    val providersWithModelsFlow: Flow<List<ProviderWithModels>> = providerDao.observeProvidersWithModels()

    fun maskStoredKey(encryptedKey: String): String = CryptoKeyStore.maskKey(keyStore.decrypt(encryptedKey))

    suspend fun createProvider(
        name: String, protocol: ApiProtocol, baseUrl: String, plainApiKey: String,
        customHeadersJson: String, initialModels: List<PresetModelSpec> = emptyList()
    ): Long {
        val providerId = providerDao.insertProvider(
            ProviderEntity(
                name = name.trim(), protocol = protocol.name, baseUrl = baseUrl.trim(),
                encryptedApiKey = keyStore.encrypt(plainApiKey.trim()),
                customHeadersJson = customHeadersJson.trim(), enabled = true, sortOrder = providerDao.countProviders()
            )
        )
        if (initialModels.isNotEmpty()) {
            providerDao.insertModels(initialModels.mapIndexed { idx, s ->
                ModelEntity(providerId = providerId, displayName = s.displayName, modelId = s.modelId, supportsVision = s.supportsVision, enabled = true, sortOrder = idx)
            })
        }
        return providerId
    }

    suspend fun updateProvider(
        existing: ProviderEntity, name: String, protocol: ApiProtocol, baseUrl: String,
        newPlainApiKey: String?, customHeadersJson: String, enabled: Boolean
    ) {
        providerDao.updateProvider(
            existing.copy(
                name = name.trim(), protocol = protocol.name, baseUrl = baseUrl.trim(),
                encryptedApiKey = newPlainApiKey?.let { keyStore.encrypt(it.trim()) } ?: existing.encryptedApiKey,
                customHeadersJson = customHeadersJson.trim(), enabled = enabled
            )
        )
    }

    suspend fun toggleProviderEnabled(provider: ProviderEntity, enabled: Boolean) =
        providerDao.updateProvider(provider.copy(enabled = enabled))

    suspend fun deleteProvider(provider: ProviderEntity) = providerDao.deleteProvider(provider)

    suspend fun saveModel(model: ModelEntity): Long =
        if (model.id == 0L) providerDao.insertModel(model) else { providerDao.updateModel(model); model.id }

    suspend fun deleteModel(model: ModelEntity) = providerDao.deleteModel(model)

    suspend fun addRemoteModelsToProvider(providerId: Long, selected: List<RemoteModel>) {
        val existingIds = providerDao.getProvidersWithModelsOnce()
            .firstOrNull { it.provider.id == providerId }?.models?.mapTo(hashSetOf()) { it.modelId } ?: emptySet()
        val toInsert = selected.filter { it.id !in existingIds }.mapIndexed { idx, r ->
            ModelEntity(providerId = providerId, displayName = r.displayName, modelId = r.id, supportsVision = r.supportsVisionHint, enabled = true, sortOrder = existingIds.size + idx)
        }
        if (toInsert.isNotEmpty()) providerDao.insertModels(toInsert)
    }

    suspend fun fetchRemoteModels(provider: ProviderEntity): List<RemoteModel> = createLlmProvider(provider).listModels()
    suspend fun testModelConnection(provider: ProviderEntity, modelId: String): Long = createLlmProvider(provider).testConnection(modelId)
    suspend fun streamChat(provider: ProviderEntity, model: ModelEntity, request: ChatRequest): Flow<ChatDelta> =
        createLlmProvider(provider).streamChat(request)

    private suspend fun createLlmProvider(provider: ProviderEntity): LlmProvider {
        val settings = settingsDataStore.settingsFlow.first()
        val timeoutSec = settings.requestTimeoutSec.toLong().coerceIn(15L, 180L)
        val client = baseHttpClient.newBuilder()
            .connectTimeout(timeoutSec.coerceAtMost(20L), TimeUnit.SECONDS)
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .writeTimeout(timeoutSec, TimeUnit.SECONDS)
            .dns(Ipv4FirstDns)
            .apply { parseHttpProxy(settings.httpProxy)?.let(::proxy) }
            .build()
        val key = keyStore.decrypt(provider.encryptedApiKey)
        val headers = SseParser.parseCustomHeaders(provider.customHeadersJson)
        return when (provider.apiProtocol) {
            ApiProtocol.OPENAI_COMPATIBLE -> OpenAiCompatibleProvider(client, provider.baseUrl, key, headers)
            ApiProtocol.GEMINI_NATIVE -> GeminiProvider(client, provider.baseUrl, key, headers)
            ApiProtocol.ANTHROPIC_NATIVE -> throw LlmException.ApiError(-1, "Anthropic 原生协议暂未接入，请先使用 OpenAI 兼容或 Google Gemini 原生协议", true)
        }
    }

    private fun parseHttpProxy(raw: String): Proxy? {
        val cleaned = raw.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        val colon = cleaned.lastIndexOf(':')
        if (colon <= 0 || colon == cleaned.lastIndex) return null
        val host = cleaned.substring(0, colon).trim()
        val port = cleaned.substring(colon + 1).trim().toIntOrNull() ?: return null
        return if (host.isNotEmpty() && port in 1..65535) Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port)) else null
    }

    private object Ipv4FirstDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            Dns.SYSTEM.lookup(hostname).sortedBy { if (it is Inet4Address) 0 else 1 }
    }
}
