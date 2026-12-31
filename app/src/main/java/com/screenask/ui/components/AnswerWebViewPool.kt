package com.screenask.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.screenask.ScreenAskApp
import com.screenask.overlay.OverlayWindowHelper

/** 池化复用中的离线公式渲染 WebView 句柄 */
class PooledAnswerWebView internal constructor(
    internal val contextWrapper: MutableContextWrapper,
    val webView: WebView
) {
    @Volatile
    var isPageReady: Boolean = false
        internal set

    internal var onPageReady: (() -> Unit)? = null
}

/**
 * 单槽热复用离线 WebView 池：
 * 1. 使用 MutableContextWrapper 托管 WebView，归还时切回 Application 主题上下文，彻底杜绝 Service/Overlay 内存泄漏；
 * 2. 卡片打开瞬间提前预热 render.html（markdown-it + KaTeX），用户点发送时首字 <15ms 上屏；
 * 3. 收起悬浮窗时不销毁 V8/DOM 引擎，再次唤出零白屏；在系统低内存或服务销毁时彻底回收。
 */
class AnswerWebViewPool(applicationContext: Context) {
    private val appContext = applicationContext.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val themedAppContext by lazy { OverlayWindowHelper.createThemedContext(appContext) }

    private var idleEntry: PooledAnswerWebView? = null
    private var checkedOutCount = 0

    /** 在主线程空闲时提前预热 1 个离线 WebView（仅当池空且当前未占用时生效） */
    fun prewarm() {
        runOnMain {
            if (idleEntry != null || checkedOutCount > 0) return@runOnMain
            runCatching {
                idleEntry = createPooledEntry(themedAppContext)
            }
        }
    }

    /** 借出一个已加载或正在加载 render.html 的 WebView，并切换至当前宿主主题上下文 */
    fun acquire(hostContext: Context): PooledAnswerWebView {
        val hostThemed = OverlayWindowHelper.createThemedContext(hostContext)
        val entry = idleEntry?.also {
            idleEntry = null
            detachFromParent(it.webView)
            it.contextWrapper.baseContext = hostThemed
            it.webView.visibility = View.VISIBLE
            it.webView.onResume()
        } ?: createPooledEntry(hostThemed)
        checkedOutCount += 1
        return entry
    }

    /** 归还 WebView 至热池：解除父视图挂载、清空旧卡片内容并切回 Application 上下文 */
    fun release(entry: PooledAnswerWebView, clearDom: Boolean = true) {
        checkedOutCount = (checkedOutCount - 1).coerceAtLeast(0)
        entry.onPageReady = null
        detachFromParent(entry.webView)
        entry.contextWrapper.baseContext = themedAppContext
        entry.webView.visibility = View.VISIBLE
        if (clearDom && entry.isPageReady) {
            runCatching {
                entry.webView.evaluateJavascript(
                    "if(window.ScreenAskRenderer){window.ScreenAskRenderer.clear();}",
                    null
                )
            }
        }
        if (idleEntry == null) {
            runCatching { entry.webView.onPause() }
            idleEntry = entry
        } else {
            destroyEntry(entry)
        }
    }

    /** 低内存或无障碍服务退出时销毁池中空闲 WebView */
    fun destroyIdle() {
        runOnMain {
            idleEntry?.let { entry ->
                idleEntry = null
                destroyEntry(entry)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createPooledEntry(initialThemedContext: Context): PooledAnswerWebView {
        ScreenAskApp.ensureWebViewPreparedForLongCapture()
        val wrapper = MutableContextWrapper(initialThemedContext)
        lateinit var entry: PooledAnswerWebView
        val webView = WebView(wrapper).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.TRANSPARENT)
            overScrollMode = WebView.OVER_SCROLL_IF_CONTENT_SCROLLS
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = false
                allowFileAccess = true
                allowContentAccess = false
                blockNetworkLoads = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                builtInZoomControls = false
                displayZoomControls = false
                useWideViewPort = false
                loadWithOverviewMode = false
                textZoom = 100
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                    request?.url?.scheme != "file"

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url?.startsWith(RENDER_HTML_URL) == true) {
                        entry.isPageReady = true
                        entry.onPageReady?.invoke()
                    }
                }
            }
        }
        entry = PooledAnswerWebView(wrapper, webView)
        webView.loadUrl(RENDER_HTML_URL)
        return entry
    }

    private fun detachFromParent(webView: WebView) {
        (webView.parent as? ViewGroup)?.removeView(webView)
    }

    private fun destroyEntry(entry: PooledAnswerWebView) {
        entry.onPageReady = null
        detachFromParent(entry.webView)
        runCatching {
            entry.webView.stopLoading()
            entry.webView.loadUrl("about:blank")
            entry.webView.removeAllViews()
            entry.webView.destroy()
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    companion object {
        const val RENDER_HTML_URL = "file:///android_asset/web/render.html"
    }
}
