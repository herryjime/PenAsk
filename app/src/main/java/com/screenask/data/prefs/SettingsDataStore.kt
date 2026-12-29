package com.screenask.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.screenAskDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "screenask_settings"
)

/**
 * Gemini 推理思考速度档位（平衡解题首字速度与推理深度）
 */
enum class GeminiThinkingMode(val label: String, val shortLabel: String) {
    FAST("极速（关闭/极低思考，约 1-2 秒出字）", "⚡极速"),
    BALANCED("轻量思考（推荐，边思考边流式输出）", "🧠轻量"),
    DEEP("深度思考（高难题，实时展示思考流）", "🔬深度"),
    AUTO("模型默认（不传思考参数）", "自动");

    companion object {
        fun fromStored(value: String?): GeminiThinkingMode {
            return entries.firstOrNull { it.name == value } ?: BALANCED
        }
    }
}

/**
 * 悬浮球在特定屏幕方向下的停靠位置（按比例保存，兼容不同分辨率与分屏）
 */
data class FloatingBallDockPosition(
    val dockRight: Boolean = true,
    val yFraction: Float = 0.38f
)

/**
 * 应用运行时偏好配置快照
 */
data class AppSettings(
    val floatingBallEnabled: Boolean = true,
    val ballSizeDp: Int = 46,
    val ballAlpha: Float = 0.88f,
    val autoSemiHide: Boolean = true,
    /**
     * 悬浮提问卡片默认使用 TYPE_APPLICATION_OVERLAY（false），防止在 MagicOS 上遮挡软键盘；
     * 开启后可切换为 TYPE_ACCESSIBILITY_OVERLAY 进行兼容测试。
     */
    val useAccessibilityOverlayForPopup: Boolean = false,
    /** 框选松手后是否直接弹出提问卡片（默认关闭，显示底部快捷操作条） */
    val instantPopupOnCropRelease: Boolean = false,
    val portraitDock: FloatingBallDockPosition = FloatingBallDockPosition(dockRight = true, yFraction = 0.42f),
    val landscapeDock: FloatingBallDockPosition = FloatingBallDockPosition(dockRight = true, yFraction = 0.36f),
    /** 全局默认 System Prompt（F7.1，单模型专属配置优先级更高） */
    val defaultSystemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    /** 上传图片长边最大像素（1024 / 1536 / 2048，默认 1536 兼顾公式清晰度与上传速度） */
    val imageMaxEdgePx: Int = 1536,
    /** JPEG 压缩质量（默认 80） */
    val jpegQuality: Int = 80,
    /** 请求超时秒数（默认 60 秒） */
    val requestTimeoutSec: Int = 60,
    /** 解答正文字号（px，默认 15） */
    val answerFontSizePx: Int = 15,
    /** 可选 HTTP 代理（格式 host:port，如 127.0.0.1:7890；留空跟随系统网络/VPN） */
    val httpProxy: String = "",
    /** Gemini 思考模式默认档位（默认轻量思考并开启思考流，避免静默长耗时超时） */
    val geminiThinkingMode: GeminiThinkingMode = GeminiThinkingMode.BALANCED,
    /** 自动记住上次在悬浮卡片中选中的模型记录 ID */
    val lastSelectedModelDbId: Long = -1L,
    /** 记住当前锁定的悬浮卡片会话 ID（未点右上角 + 号前始终回到该卡片） */
    val lastActiveSessionId: Long = -1L
) {
    companion object {
        const val DEFAULT_SYSTEM_PROMPT =
            "你是一位严谨耐心的学科老师。请先准确识别图片中被圈出的题目或手写内容，再分步骤清晰推导，最后用加粗标出最终答案。数学与物理公式请使用标准 LaTeX 语法（行内 \$...\$，独立 \$\$...\$\$）。默认使用简体中文回答。"
    }
}

/**
 * 基于 Preferences DataStore 的轻量配置存储
 */
class SettingsDataStore(context: Context) {

    private val dataStore = context.applicationContext.screenAskDataStore

    val settingsFlow: Flow<AppSettings> = dataStore.data.map { prefs ->
        AppSettings(
            floatingBallEnabled = prefs[KEY_FLOATING_BALL_ENABLED] ?: true,
            ballSizeDp = (prefs[KEY_BALL_SIZE_DP] ?: 46).coerceIn(36, 56),
            ballAlpha = (prefs[KEY_BALL_ALPHA] ?: 0.88f).coerceIn(0.30f, 1.0f),
            autoSemiHide = prefs[KEY_AUTO_SEMI_HIDE] ?: true,
            useAccessibilityOverlayForPopup = prefs[KEY_POPUP_USE_A11Y_OVERLAY] ?: false,
            instantPopupOnCropRelease = prefs[KEY_INSTANT_POPUP_ON_RELEASE] ?: false,
            portraitDock = FloatingBallDockPosition(
                dockRight = prefs[KEY_PORTRAIT_DOCK_RIGHT] ?: true,
                yFraction = (prefs[KEY_PORTRAIT_Y_FRACTION] ?: 0.42f).coerceIn(0.05f, 0.92f)
            ),
            landscapeDock = FloatingBallDockPosition(
                dockRight = prefs[KEY_LANDSCAPE_DOCK_RIGHT] ?: true,
                yFraction = (prefs[KEY_LANDSCAPE_Y_FRACTION] ?: 0.36f).coerceIn(0.05f, 0.92f)
            ),
            defaultSystemPrompt = prefs[KEY_DEFAULT_SYSTEM_PROMPT]
                ?.takeIf { it.isNotBlank() }
                ?: AppSettings.DEFAULT_SYSTEM_PROMPT,
            imageMaxEdgePx = (prefs[KEY_IMAGE_MAX_EDGE_PX] ?: 1536).coerceIn(512, 4096),
            jpegQuality = (prefs[KEY_JPEG_QUALITY] ?: 80).coerceIn(50, 100),
            requestTimeoutSec = (prefs[KEY_REQUEST_TIMEOUT_SEC] ?: 60).coerceIn(15, 180),
            answerFontSizePx = (prefs[KEY_ANSWER_FONT_SIZE_PX] ?: 15).coerceIn(12, 22),
            httpProxy = prefs[KEY_HTTP_PROXY].orEmpty().trim(),
            geminiThinkingMode = GeminiThinkingMode.fromStored(prefs[KEY_GEMINI_THINKING_MODE]),
            lastSelectedModelDbId = prefs[KEY_LAST_SELECTED_MODEL_DB_ID] ?: -1L,
            lastActiveSessionId = prefs[KEY_LAST_ACTIVE_SESSION_ID] ?: -1L
        )
    }

    suspend fun setFloatingBallEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_FLOATING_BALL_ENABLED] = enabled }
    }

    suspend fun setBallSizeDp(sizeDp: Int) {
        dataStore.edit { it[KEY_BALL_SIZE_DP] = sizeDp.coerceIn(36, 56) }
    }

    suspend fun setBallAlpha(alpha: Float) {
        dataStore.edit { it[KEY_BALL_ALPHA] = alpha.coerceIn(0.30f, 1.0f) }
    }

    suspend fun setAutoSemiHide(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTO_SEMI_HIDE] = enabled }
    }

    suspend fun setUseAccessibilityOverlayForPopup(useA11y: Boolean) {
        dataStore.edit { it[KEY_POPUP_USE_A11Y_OVERLAY] = useA11y }
    }

    suspend fun setInstantPopupOnCropRelease(enabled: Boolean) {
        dataStore.edit { it[KEY_INSTANT_POPUP_ON_RELEASE] = enabled }
    }

    suspend fun setDefaultSystemPrompt(prompt: String) {
        dataStore.edit { it[KEY_DEFAULT_SYSTEM_PROMPT] = prompt.trim() }
    }

    suspend fun setImageMaxEdgePx(maxEdgePx: Int) {
        dataStore.edit { it[KEY_IMAGE_MAX_EDGE_PX] = maxEdgePx.coerceIn(512, 4096) }
    }

    suspend fun setJpegQuality(quality: Int) {
        dataStore.edit { it[KEY_JPEG_QUALITY] = quality.coerceIn(50, 100) }
    }

    suspend fun setRequestTimeoutSec(seconds: Int) {
        dataStore.edit { it[KEY_REQUEST_TIMEOUT_SEC] = seconds.coerceIn(15, 180) }
    }

    suspend fun setAnswerFontSizePx(sizePx: Int) {
        dataStore.edit { it[KEY_ANSWER_FONT_SIZE_PX] = sizePx.coerceIn(12, 22) }
    }

    suspend fun setHttpProxy(proxy: String) {
        dataStore.edit { it[KEY_HTTP_PROXY] = proxy.trim() }
    }

    suspend fun setGeminiThinkingMode(mode: GeminiThinkingMode) {
        dataStore.edit { it[KEY_GEMINI_THINKING_MODE] = mode.name }
    }

    suspend fun setLastSelectedModelDbId(modelDbId: Long) {
        dataStore.edit { it[KEY_LAST_SELECTED_MODEL_DB_ID] = modelDbId }
    }

    suspend fun setLastActiveSessionId(sessionId: Long) {
        dataStore.edit { it[KEY_LAST_ACTIVE_SESSION_ID] = sessionId }
    }

    suspend fun saveDockPosition(isLandscape: Boolean, dockRight: Boolean, yFraction: Float) {
        val clampedY = yFraction.coerceIn(0.05f, 0.92f)
        dataStore.edit { prefs ->
            if (isLandscape) {
                prefs[KEY_LANDSCAPE_DOCK_RIGHT] = dockRight
                prefs[KEY_LANDSCAPE_Y_FRACTION] = clampedY
            } else {
                prefs[KEY_PORTRAIT_DOCK_RIGHT] = dockRight
                prefs[KEY_PORTRAIT_Y_FRACTION] = clampedY
            }
        }
    }

    private companion object {
        val KEY_FLOATING_BALL_ENABLED = booleanPreferencesKey("floating_ball_enabled")
        val KEY_BALL_SIZE_DP = intPreferencesKey("ball_size_dp")
        val KEY_BALL_ALPHA = floatPreferencesKey("ball_alpha")
        val KEY_AUTO_SEMI_HIDE = booleanPreferencesKey("auto_semi_hide")
        val KEY_POPUP_USE_A11Y_OVERLAY = booleanPreferencesKey("popup_use_a11y_overlay")
        val KEY_INSTANT_POPUP_ON_RELEASE = booleanPreferencesKey("instant_popup_on_release")
        val KEY_PORTRAIT_DOCK_RIGHT = booleanPreferencesKey("portrait_dock_right")
        val KEY_PORTRAIT_Y_FRACTION = floatPreferencesKey("portrait_y_fraction")
        val KEY_LANDSCAPE_DOCK_RIGHT = booleanPreferencesKey("landscape_dock_right")
        val KEY_LANDSCAPE_Y_FRACTION = floatPreferencesKey("landscape_y_fraction")
        val KEY_DEFAULT_SYSTEM_PROMPT = stringPreferencesKey("default_system_prompt")
        val KEY_IMAGE_MAX_EDGE_PX = intPreferencesKey("image_max_edge_px")
        val KEY_JPEG_QUALITY = intPreferencesKey("jpeg_quality")
        val KEY_REQUEST_TIMEOUT_SEC = intPreferencesKey("request_timeout_sec")
        val KEY_ANSWER_FONT_SIZE_PX = intPreferencesKey("answer_font_size_px")
        val KEY_HTTP_PROXY = stringPreferencesKey("http_proxy")
        val KEY_GEMINI_THINKING_MODE = stringPreferencesKey("gemini_thinking_mode")
        val KEY_LAST_SELECTED_MODEL_DB_ID = longPreferencesKey("last_selected_model_db_id")
        val KEY_LAST_ACTIVE_SESSION_ID = longPreferencesKey("last_active_session_id")
    }
}
