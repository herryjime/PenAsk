package com.screenask

import android.app.Application
import android.content.ComponentCallbacks2
import android.webkit.WebView
import com.screenask.capture.ImageEncodeCache
import com.screenask.capture.NoOpOcrEngine
import com.screenask.capture.OcrEngine
import com.screenask.data.HistoryRepository
import com.screenask.data.ProviderRepository
import com.screenask.data.crypto.CryptoKeyStore
import com.screenask.data.db.ScreenAskDatabase
import com.screenask.data.prefs.SettingsDataStore
import com.screenask.provider.HttpClientPool
import com.screenask.ui.components.AnswerWebViewPool
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

data class ServiceRuntimeStatus(
    val accessibilityConnected: Boolean = false,
    val floatingBallVisible: Boolean = false,
    val hasMinimizedSession: Boolean = false,
    val lastCaptureDebugInfo: String? = null
)

/**
 * 零框架开销的懒加载依赖容器：
 * 1. Application.onCreate() 不再在主线程提前打开 Room、Keystore 或 OkHttp，实现极速冷启动；
 * 2. 统一响应系统 onTrimMemory()，按需回收缩略图、空闲连接、编码缓存与闲置 WebView，绝不反向唤醒未初始化模块。
 */
class AppContainer(application: Application) {
    private val appContext = application.applicationContext

    private val settingsDataStoreLazy = lazy { SettingsDataStore(appContext) }
    private val ocrEngineLazy = lazy<OcrEngine> { NoOpOcrEngine() }
    private val cryptoKeyStoreLazy = lazy { CryptoKeyStore() }
    private val databaseLazy = lazy { ScreenAskDatabase.build(appContext) }
    private val httpClientPoolLazy = lazy { HttpClientPool() }
    private val imageEncodeCacheLazy = lazy { ImageEncodeCache() }
    private val answerWebViewPoolLazy = lazy { AnswerWebViewPool(appContext) }
    private val providerRepositoryLazy = lazy {
        ProviderRepository(
            providerDao = database.providerDao(),
            keyStore = cryptoKeyStore,
            settingsDataStore = settingsDataStore,
            httpClientPool = httpClientPool
        )
    }
    private val historyRepositoryLazy = lazy {
        HistoryRepository(appContext, database.chatHistoryDao())
    }

    val settingsDataStore: SettingsDataStore get() = settingsDataStoreLazy.value
    val ocrEngine: OcrEngine get() = ocrEngineLazy.value
    val cryptoKeyStore: CryptoKeyStore get() = cryptoKeyStoreLazy.value
    val database: ScreenAskDatabase get() = databaseLazy.value
    val httpClientPool: HttpClientPool get() = httpClientPoolLazy.value
    val imageEncodeCache: ImageEncodeCache get() = imageEncodeCacheLazy.value
    val answerWebViewPool: AnswerWebViewPool get() = answerWebViewPoolLazy.value
    val providerRepository: ProviderRepository get() = providerRepositoryLazy.value
    val historyRepository: HistoryRepository get() = historyRepositoryLazy.value

    private val _serviceStatus = MutableStateFlow(ServiceRuntimeStatus())
    val serviceStatus: StateFlow<ServiceRuntimeStatus> = _serviceStatus.asStateFlow()

    fun updateServiceStatus(transform: (ServiceRuntimeStatus) -> ServiceRuntimeStatus) {
        _serviceStatus.value = transform(_serviceStatus.value)
    }

    /** 响应系统内存压力分级回收缓存，保持后台挂起时极低常驻内存 */
    fun onTrimMemory(level: Int) {
        if (historyRepositoryLazy.isInitialized()) {
            historyRepositoryLazy.value.trimMemory()
        }
        if (httpClientPoolLazy.isInitialized()) {
            httpClientPoolLazy.value.evictIdleConnections()
        }
        @Suppress("DEPRECATION")
        val aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
            level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        if (aggressive) {
            if (imageEncodeCacheLazy.isInitialized()) {
                imageEncodeCacheLazy.value.clear()
            }
            if (cryptoKeyStoreLazy.isInitialized()) {
                cryptoKeyStoreLazy.value.clearDisplayCache()
            }
            if (answerWebViewPoolLazy.isInitialized()) {
                answerWebViewPoolLazy.value.destroyIdle()
            }
        }
    }

    /** 无障碍服务销毁时释放所有浮层相关的温热缓存 */
    fun releaseOverlayResources() {
        if (imageEncodeCacheLazy.isInitialized()) {
            imageEncodeCacheLazy.value.clear()
        }
        if (answerWebViewPoolLazy.isInitialized()) {
            answerWebViewPoolLazy.value.destroyIdle()
        }
    }
}

class ScreenAskApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::container.isInitialized) {
            container.onTrimMemory(level)
        }
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        if (::container.isInitialized) {
            container.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        }
    }

    companion object {
        private val webViewConfigured = AtomicBoolean(false)

        /** 创建 WebView 前强制调用 enableSlowWholeDocumentDraw()，避免长图导出下半截变白 */
        fun ensureWebViewPreparedForLongCapture() {
            if (webViewConfigured.compareAndSet(false, true)) {
                WebView.enableSlowWholeDocumentDraw()
            }
        }
    }
}
