package com.screenask.ui.components

import android.annotation.SuppressLint
import android.graphics.Color
import android.util.Base64
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.screenask.ScreenAskApp
import com.screenask.overlay.OverlayWindowHelper
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets

/**
 * 传入离线 WebView 渲染的单轮问答视图数据
 */
@Serializable
data class ConversationTurnUi(
    val key: String,
    val userPrompt: String,
    val reasoning: String = "",
    val answer: String = "",
    val modelName: String = ""
)

/**
 * 本地离线多轮 Markdown + KaTeX 数学/化学公式 + highlight.js 代码高亮渲染组件：
 * - 在创建任何 WebView 实例前强制调用 WebView.enableSlowWholeDocumentDraw()；
 * - 使用 ContextThemeWrapper 包装 Service 上下文；
 * - 严格开启 blockNetworkLoads = true 纯离线加载；
 * - 多轮问答整组以 JSON -> UTF-8 Base64 传入，render.html 内部按轮次差分更新，历史轮次不闪动。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MarkdownWebView(
    turns: List<ConversationTurnUi>,
    isStreaming: Boolean,
    modifier: Modifier = Modifier,
    fontSizePx: Int = 15,
    darkTheme: Boolean = isSystemInDarkTheme()
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pageReady by remember { mutableStateOf(false) }

    fun pushStateToJs(webView: WebView) {
        val json = Json.encodeToString(turns)
        val b64 = encodeUtf8Base64(json)
        val js = buildString {
            append("if(window.ScreenAskRenderer){")
            append("window.ScreenAskRenderer.setTheme(").append(darkTheme).append(");")
            append("window.ScreenAskRenderer.setFontSize(").append(fontSizePx).append(");")
            append("window.ScreenAskRenderer.updateConversation('")
            append(b64)
            append("',")
            append(isStreaming)
            append(");}")
        }
        webView.evaluateJavascript(js, null)
    }

    LaunchedEffect(pageReady, turns, isStreaming, darkTheme, fontSizePx) {
        val wv = webViewRef
        if (wv != null && pageReady) {
            pushStateToJs(wv)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                try {
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.removeAllViews()
                    wv.destroy()
                } catch (_: Exception) {
                }
            }
            webViewRef = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            ScreenAskApp.ensureWebViewPreparedForLongCapture()
            val themedContext = OverlayWindowHelper.createThemedContext(context)

            WebView(themedContext).apply {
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
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val scheme = request?.url?.scheme ?: return true
                        return scheme != "file"
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (url != null && url.startsWith("file:///android_asset/web/render.html")) {
                            pageReady = true
                            view?.let { pushStateToJs(it) }
                        }
                    }
                }

                webViewRef = this
                loadUrl("file:///android_asset/web/render.html")
            }
        }
    )
}

private fun encodeUtf8Base64(text: String): String {
    if (text.isEmpty()) return ""
    return Base64.encodeToString(text.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
}
