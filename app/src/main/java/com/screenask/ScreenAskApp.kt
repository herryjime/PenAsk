package com.screenask

import android.app.Application
import android.webkit.WebView
import com.screenask.capture.NoOpOcrEngine
import com.screenask.capture.OcrEngine
import com.screenask.data.HistoryRepository
import com.screenask.data.ProviderRepository
import com.screenask.data.crypto.CryptoKeyStore
import com.screenask.data.db.ScreenAskDatabase
import com.screenask.data.prefs.SettingsDataStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 轻量全局服务运行态（供主界面实时观察无障碍服务与悬浮窗状态）
 */
data class ServiceRuntimeStatus(
    val accessibilityConnected: Boolean = false,
    val floatingBallVisible: Boolean = false,
    val hasMinimizedSession: Boolean = false,
    val lastCaptureDebugInfo: String? = null
)

/**
 * 轻量手动依赖容器（不引入 Hilt/Dagger 等重型框架）
 */
class AppContainer(application: Application) {
    val settingsDataStore: SettingsDataStore = SettingsDataStore(application)
    val ocrEngine: OcrEngine = NoOpOcrEngine()
    val cryptoKeyStore: CryptoKeyStore = CryptoKeyStore()
    val database: ScreenAskDatabase = ScreenAskDatabase.build(application)

    // 共享底层连接池与线程池，各次请求按需通过 newBuilder() 覆写超时配置
    val baseHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    val providerRepository: ProviderRepository = ProviderRepository(
        providerDao = database.providerDao(),
        keyStore = cryptoKeyStore,
        settingsDataStore = settingsDataStore,
        baseHttpClient = baseHttpClient
    )

    val historyRepository: HistoryRepository = HistoryRepository(
        context = application,
        historyDao = database.chatHistoryDao()
    )

    private val _serviceStatus = MutableStateFlow(ServiceRuntimeStatus())
    val serviceStatus: StateFlow<ServiceRuntimeStatus> = _serviceStatus.asStateFlow()

    fun updateServiceStatus(transform: (ServiceRuntimeStatus) -> ServiceRuntimeStatus) {
        _serviceStatus.value = transform(_serviceStatus.value)
    }
}

/**
 * ScreenAsk Application 入口
 */
class ScreenAskApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    companion object {
        private val webViewConfigured = AtomicBoolean(false)

        /**
         * 创建任何 WebView 实例前的强制前置初始化入口：
         * 调用 enableSlowWholeDocumentDraw()，确保后续 M3 导出解答长图时完整绘制超出视口内容，避免下半截变白。
         */
        fun ensureWebViewPreparedForLongCapture() {
            if (webViewConfigured.compareAndSet(false, true)) {
                WebView.enableSlowWholeDocumentDraw()
            }
        }
    }
}
