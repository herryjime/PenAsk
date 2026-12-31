package com.screenask.ui.components

import android.os.SystemClock
import android.util.Base64
import android.view.View
import android.webkit.WebView
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.screenask.overlay.StreamRenderThrottlePolicy
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets

@Immutable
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
 * 纯离线多轮 Markdown + KaTeX + 按需 highlight.js WebView 组件：
 * 从 [AnswerWebViewPool] 借用热 WebView，退出时归还池中而非重建引擎，并支持可见性瞬切保留滚动位置。
 */
@Composable
fun MarkdownWebView(
    webViewPool: AnswerWebViewPool,
    turns: List<ConversationTurnUi>,
    isStreaming: Boolean,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    fontSizePx: Int = 15,
    darkTheme: Boolean = isSystemInDarkTheme()
) {
    var pooledEntry by remember { mutableStateOf<PooledAnswerWebView?>(null) }
    var pageReady by remember { mutableStateOf(false) }
    val latestSnapshot by rememberUpdatedState(RenderPushSnapshot(turns, isStreaming, darkTheme, fontSizePx))
    val lastPushedRef = remember { arrayOfNulls<RenderPushSnapshot>(1) }
    val throttlePolicy = remember { StreamRenderThrottlePolicy() }

    fun pushToJs(wv: WebView, s: RenderPushSnapshot) {
        if (lastPushedRef[0] == s) return
        lastPushedRef[0] = s
        val b64 = Base64.encodeToString(
            Json.encodeToString(s.turns).toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP
        )
        wv.evaluateJavascript(
            "if(window.ScreenAskRenderer){window.ScreenAskRenderer.setTheme(${s.darkTheme});window.ScreenAskRenderer.setFontSize(${s.fontSizePx});window.ScreenAskRenderer.updateConversation('$b64',${s.isStreaming});}",
            null
        )
        throttlePolicy.markEmitted(SystemClock.uptimeMillis())
    }

    LaunchedEffect(pageReady, turns, isStreaming, darkTheme, fontSizePx) {
        val wv = pooledEntry?.webView ?: return@LaunchedEffect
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

    DisposableEffect(webViewPool) {
        onDispose {
            lastPushedRef[0] = null
            throttlePolicy.reset()
            pooledEntry?.let { entry ->
                pooledEntry = null
                webViewPool.release(entry, clearDom = true)
            }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val entry = webViewPool.acquire(ctx)
            pooledEntry = entry
            if (entry.isPageReady) {
                pageReady = true
                lastPushedRef[0] = null
                pushToJs(entry.webView, latestSnapshot)
            } else {
                entry.onPageReady = {
                    pageReady = true
                    lastPushedRef[0] = null
                    pushToJs(entry.webView, latestSnapshot)
                }
            }
            entry.webView.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            entry.webView
        },
        update = { webView ->
            val targetVis = if (visible) View.VISIBLE else View.INVISIBLE
            if (webView.visibility != targetVis) {
                webView.visibility = targetVis
            }
        }
    )
}
