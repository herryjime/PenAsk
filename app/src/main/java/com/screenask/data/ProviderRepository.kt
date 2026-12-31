package com.screenask.data

import androidx.compose.runtime.Immutable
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
import com.screenask.provider.HttpClientPool
import com.screenask.provider.LlmException
import com.screenask.provider.LlmProvider
import com.screenask.provider.OpenAiCompatibleProvider
import com.screenask.provider.PresetModelSpec
import com.screenask.provider.RemoteModel
import com.screenask.provider.SseParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

@Immutable
data class SelectableModelItem(
    val provider: ProviderEntity,
    val model: ModelEntity
)

/**
 * 供应商与模型业务仓库：
 * 统一封装 Room 持久化、Keystore 缓存加解密、HttpClientPool 连接复用与静默 DNS 预热。
 */
class ProviderRepository(
    private val providerDao: ProviderDao,
    private val keyStore: CryptoKeyStore,
    private val settingsDataStore: SettingsDataStore,
    private val httpClientPool: HttpClientPool
) {
    val providersWithModelsFlow: Flow<List<ProviderWithModels>> =
        providerDao.observeProvidersWithModels().distinctUntilChanged()

    /** 返回缓存后的脱敏 API Key，避免 Compose 重组期间触发 Keystore Binder IPC */
    fun maskStoredKey(encryptedKey: String): String = keyStore.maskEncrypted(encryptedKey)

    suspend fun createProvider(
        name: String,
        protocol: ApiProtocol,
        baseUrl: String,
        plainApiKey: String,
        customHeadersJson: String,
        initialModels: List<PresetModelSpec> = emptyList()
    ): Long {
        val encrypted = withContext(Dispatchers.IO) { keyStore.encrypt(plainApiKey.trim()) }
        val providerId = providerDao.insertProvider(
            ProviderEntity(
                name = name.trim(),
                protocol = protocol.name,
                baseUrl = baseUrl.trim(),
                encryptedApiKey = encrypted,
                customHeadersJson = customHeadersJson.trim(),
                enabled = true,
                sortOrder = providerDao.countProviders()
            )
        )
        if (initialModels.isNotEmpty()) {
            providerDao.insertModels(
                initialModels.mapIndexed { idx, s ->
                    ModelEntity(
                        providerId = providerId,
                        displayName = s.displayName,
                        modelId = s.modelId,
                        supportsVision = s.supportsVision,
                        enabled = true,
                        sortOrder = idx
                    )
                }
            )
        }
        return providerId
    }

    suspend fun updateProvider(
        existing: ProviderEntity,
        name: String,
        protocol: ApiProtocol,
        baseUrl: String,
        newPlainApiKey: String?,
        customHeadersJson: String,
        enabled: Boolean
    ) {
        val encrypted = if (newPlainApiKey != null) {
            withContext(Dispatchers.IO) { keyStore.encrypt(newPlainApiKey.trim()) }
        } else {
            existing.encryptedApiKey
        }
        providerDao.updateProvider(
            existing.copy(
                name = name.trim(),
                protocol = protocol.name,
                baseUrl = baseUrl.trim(),
                encryptedApiKey = encrypted,
                customHeadersJson = customHeadersJson.trim(),
                enabled = enabled
            )
        )
    }

    suspend fun toggleProviderEnabled(provider: ProviderEntity, enabled: Boolean) =
        providerDao.updateProvider(provider.copy(enabled = enabled))

    suspend fun deleteProvider(provider: ProviderEntity) = providerDao.deleteProvider(provider)

    suspend fun saveModel(model: ModelEntity): Long =
        if (model.id == 0L) {
            providerDao.insertModel(model)
        } else {
            providerDao.updateModel(model)
            model.id
        }

    suspend fun deleteModel(model: ModelEntity) = providerDao.deleteModel(model)

    suspend fun addRemoteModelsToProvider(providerId: Long, selected: List<RemoteModel>) {
        val existingIds = providerDao.getProvidersWithModelsOnce()
            .firstOrNull { it.provider.id == providerId }
            ?.models
            ?.mapTo(hashSetOf()) { it.modelId }
            ?: emptySet()
        val toInsert = selected.filter { it.id !in existingIds }.mapIndexed { idx, r ->
            ModelEntity(
                providerId = providerId,
                displayName = r.displayName,
                modelId = r.id,
                supportsVision = r.supportsVisionHint,
                enabled = true,
                sortOrder = existingIds.size + idx
            )
        }
        if (toInsert.isNotEmpty()) providerDao.insertModels(toInsert)
    }

    suspend fun fetchRemoteModels(provider: ProviderEntity): List<RemoteModel> =
        createLlmProvider(provider).listModels()

    suspend fun testModelConnection(provider: ProviderEntity, modelId: String): Long =
        createLlmProvider(provider).testConnection(modelId)

    suspend fun streamChat(
        provider: ProviderEntity,
        model: ModelEntity,
        request: ChatRequest
    ): Flow<ChatDelta> = createLlmProvider(provider).streamChat(request)

    /** 弹出卡片时静默预热默认供应商域名 DNS（不发 API 请求，零额外费用） */
    suspend fun prewarmPreferredProviderDns(preferredModelDbId: Long? = null) {
        val targetBaseUrl = withContext(Dispatchers.IO) {
            val groups = providerDao.getProvidersWithModelsOnce()
                .filter { it.provider.enabled && it.provider.apiProtocol != ApiProtocol.ANTHROPIC_NATIVE }
            val resolvedId = preferredModelDbId ?: settingsDataStore.settingsFlow.first().lastSelectedModelDbId
            val matched = groups.firstOrNull { g -> g.models.any { it.enabled && it.id == resolvedId } }
                ?: groups.firstOrNull { g -> g.models.any { it.enabled && it.supportsVision } }
                ?: groups.firstOrNull { g -> g.models.any { it.enabled } }
            matched?.provider?.baseUrl
        } ?: return
        httpClientPool.prewarmDns(targetBaseUrl)
    }

    /** 将 Keystore 解密、Header 解析与客户端获取全部放在 IO 线程，确保主线程零卡顿 */
    private suspend fun createLlmProvider(provider: ProviderEntity): LlmProvider = withContext(Dispatchers.IO) {
        val settings = settingsDataStore.settingsFlow.first()
        val client = httpClientPool.clientFor(settings.requestTimeoutSec, settings.httpProxy)
        val key = keyStore.decrypt(provider.encryptedApiKey)
        val headers = SseParser.parseCustomHeaders(provider.customHeadersJson)
        when (provider.apiProtocol) {
            ApiProtocol.OPENAI_COMPATIBLE -> OpenAiCompatibleProvider(client, provider.baseUrl, key, headers)
            ApiProtocol.GEMINI_NATIVE -> GeminiProvider(client, provider.baseUrl, key, headers)
            ApiProtocol.ANTHROPIC_NATIVE -> throw LlmException.ApiError(
                httpCode = -1,
                message = "Anthropic 原生协议暂未接入，请先使用 OpenAI 兼容或 Google Gemini 原生协议",
                shouldPromptConfigEdit = true
            )
        }
    }
}
