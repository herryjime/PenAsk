package com.screenask.ui.components

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.SystemClock
import android.util.Base64
import android.view.ViewGroup
import android.webkit.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.screenask.ScreenAskApp
import com.screenask.overlay.OverlayWindowHelper
import com.screenask.overlay.StreamRenderThrottlePolicy
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets

@Serializable
data class ConversationTurnUi(
    val key: String,
    val userPrompt: String,
    val reasoning: String = "",
    val answer: String = "",
    val modelName: String = ""
)

private data class RenderPushSnapshot(
    val turns: List<ConversationTurnUi>,
    val isStreaming: Boolean,
    val darkTheme: Boolean,
    val fontSizePx: Int
)

/**
 * 纯离线多轮 Markdown + KaTeX + highlight.js WebView 组件：
 * 使用 ContextThemeWrapper + enableSlowWholeDocumentDraw + blockNetworkLoads，并带去重与长回答节流。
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
    val latestSnapshot by rememberUpdatedState(RenderPushSnapshot(turns, isStreaming, darkTheme, fontSizePx))
    val lastPushedRef = remember { arrayOfNulls<RenderPushSnapshot>(1) }
    val throttlePolicy = remember { StreamRenderThrottlePolicy() }

    fun pushToJs(wv: WebView, s: RenderPushSnapshot) {
        if (lastPushedRef[0] == s) return
        lastPushedRef[0] = s
        val b64 = Base64.encodeToString(Json.encodeToString(s.turns).toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        wv.evaluateJavascript(
            "if(window.ScreenAskRenderer){window.ScreenAskRenderer.setTheme(${s.darkTheme});window.ScreenAskRenderer.setFontSize(${s.fontSizePx});window.ScreenAskRenderer.updateConversation('$b64',${s.isStreaming});}",
            null
        )
        throttlePolicy.markEmitted(SystemClock.uptimeMillis())
    }

    LaunchedEffect(pageReady, turns, isStreaming, darkTheme, fontSizePx) {
        val wv = webViewRef ?: return@LaunchedEffect
        val cur = latestSnapshot
        if (!pageReady || lastPushedRef[0] == cur) return@LaunchedEffect
        if (cur.isStreaming) {
            val totalChars = cur.turns.lastOrNull()?.let { it.reasoning.length + it.answer.length } ?: 0
            val waitMs = throttlePolicy.remainingDelayMs(SystemClock.uptimeMillis(), totalChars)
            if (waitMs > 0L) delay(waitMs)
        } else {
            throttlePolicy.reset()
        }
        pushToJs(wv, cur)
    }

    DisposableEffect(Unit) {
        onDispose {
            lastPushedRef[0] = null; throttlePolicy.reset()
            webViewRef?.let { wv -> runCatching { wv.stopLoading(); wv.loadUrl("about:blank"); wv.removeAllViews(); wv.destroy() } }
            webViewRef = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            ScreenAskApp.ensureWebViewPreparedForLongCapture()
            WebView(OverlayWindowHelper.createThemedContext(ctx)).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setBackgroundColor(Color.TRANSPARENT)
                overScrollMode = WebView.OVER_SCROLL_IF_CONTENT_SCROLLS
                settings.apply {
                    javaScriptEnabled = true; domStorageEnabled = false; allowFileAccess = true
                    allowContentAccess = false; blockNetworkLoads = true; cacheMode = WebSettings.LOAD_NO_CACHE
                    builtInZoomControls = false; displayZoomControls = false; useWideViewPort = false
                    loadWithOverviewMode = false; textZoom = 100
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                        request?.url?.scheme != "file"
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (url?.startsWith("file:///android_asset/web/render.html") == true) {
                            pageReady = true; lastPushedRef[0] = null
                            view?.let { pushToJs(it, latestSnapshot) }
                        }
                    }
                }
                webViewRef = this
                loadUrl("file:///android_asset/web/render.html")
            }
        }
    )
}
