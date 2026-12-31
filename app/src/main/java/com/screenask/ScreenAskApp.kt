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
import kotlinx.coroutines.flow.*
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class ServiceRuntimeStatus(
    val accessibilityConnected: Boolean = false,
    val floatingBallVisible: Boolean = false,
    val hasMinimizedSession: Boolean = false,
    val lastCaptureDebugInfo: String? = null
)

/** 轻量手动依赖容器（零 DI 框架开销） */
class AppContainer(application: Application) {
    val settingsDataStore = SettingsDataStore(application)
    val ocrEngine: OcrEngine = NoOpOcrEngine()
    val cryptoKeyStore = CryptoKeyStore()
    val database = ScreenAskDatabase.build(application)

    val baseHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    val providerRepository = ProviderRepository(database.providerDao(), cryptoKeyStore, settingsDataStore, baseHttpClient)
    val historyRepository = HistoryRepository(application, database.chatHistoryDao())

    private val _serviceStatus = MutableStateFlow(ServiceRuntimeStatus())
    val serviceStatus: StateFlow<ServiceRuntimeStatus> = _serviceStatus.asStateFlow()

    fun updateServiceStatus(transform: (ServiceRuntimeStatus) -> ServiceRuntimeStatus) {
        _serviceStatus.value = transform(_serviceStatus.value)
    }
}

class ScreenAskApp : Application() {
    lateinit var container: AppContainer; private set
    override fun onCreate() { super.onCreate(); container = AppContainer(this) }

    companion object {
        private val webViewConfigured = AtomicBoolean(false)
        /** 创建 WebView 前强制调用 enableSlowWholeDocumentDraw()，避免长图导出下半截变白 */
        fun ensureWebViewPreparedForLongCapture() {
            if (webViewConfigured.compareAndSet(false, true)) WebView.enableSlowWholeDocumentDraw()
        }
    }
}
