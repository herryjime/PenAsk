package com.screenask.data.prefs

import android.content.Context
import androidx.compose.runtime.Immutable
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val Context.screenAskDataStore: DataStore<Preferences> by preferencesDataStore(name = "screenask_settings")

/** Gemini 推理思考速度档位 */
enum class GeminiThinkingMode(val label: String, val shortLabel: String) {
    FAST("极速（关闭/极低思考，约 1-2 秒出字）", "⚡极速"),
    BALANCED("轻量思考（推荐，边思考边流式输出）", "🧠轻量"),
    DEEP("深度思考（高难题，实时展示思考流）", "🔬深度"),
    AUTO("模型默认（不传思考参数）", "自动");

    companion object {
        fun fromStored(value: String?): GeminiThinkingMode =
            entries.firstOrNull { it.name == value } ?: BALANCED
    }
}

@Immutable
data class FloatingBallDockPosition(
    val dockRight: Boolean = true,
    val yFraction: Float = 0.38f
)

/** 应用运行时偏好配置快照（@Immutable 助力 Compose 跳过无效重组） */
@Immutable
data class AppSettings(
    val floatingBallEnabled: Boolean = true,
    val ballSizeDp: Int = 46,
    val ballAlpha: Float = 0.88f,
    val autoSemiHide: Boolean = true,
    val useAccessibilityOverlayForPopup: Boolean = false,
    val instantPopupOnCropRelease: Boolean = false,
    val portraitDock: FloatingBallDockPosition = FloatingBallDockPosition(true, 0.42f),
    val landscapeDock: FloatingBallDockPosition = FloatingBallDockPosition(true, 0.36f),
    val defaultSystemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val imageMaxEdgePx: Int = 1536,
    val jpegQuality: Int = 80,
    val requestTimeoutSec: Int = 60,
    val answerFontSizePx: Int = 15,
    val httpProxy: String = "",
    val geminiThinkingMode: GeminiThinkingMode = GeminiThinkingMode.BALANCED,
    val lastSelectedModelDbId: Long = -1L,
    val lastActiveSessionId: Long = -1L
) {
    companion object {
        const val DEFAULT_SYSTEM_PROMPT =
            "你是一位严谨耐心的学科老师。请先准确识别图片中被圈出的题目或手写内容，再分步骤清晰推导，最后用加粗标出最终答案。数学与物理公式请使用标准 LaTeX 语法（行内 \$...\$，独立 \$\$...\$\$）。默认使用简体中文回答。"
    }
}

/** 基于 Preferences DataStore 的轻量配置存储 */
class SettingsDataStore(context: Context) {
    private val dataStore = context.applicationContext.screenAskDataStore

    val settingsFlow: Flow<AppSettings> = dataStore.data
        .map { p ->
            AppSettings(
                floatingBallEnabled = p[KEY_BALL_ENABLED] ?: true,
                ballSizeDp = (p[KEY_BALL_SIZE] ?: 46).coerceIn(36, 56),
                ballAlpha = (p[KEY_BALL_ALPHA] ?: 0.88f).coerceIn(0.30f, 1.0f),
                autoSemiHide = p[KEY_AUTO_SEMI_HIDE] ?: true,
                useAccessibilityOverlayForPopup = p[KEY_POPUP_A11Y] ?: false,
                instantPopupOnCropRelease = p[KEY_INSTANT_POPUP] ?: false,
                portraitDock = FloatingBallDockPosition(
                    dockRight = p[KEY_P_RIGHT] ?: true,
                    yFraction = (p[KEY_P_Y] ?: 0.42f).coerceIn(0.05f, 0.92f)
                ),
                landscapeDock = FloatingBallDockPosition(
                    dockRight = p[KEY_L_RIGHT] ?: true,
                    yFraction = (p[KEY_L_Y] ?: 0.36f).coerceIn(0.05f, 0.92f)
                ),
                defaultSystemPrompt = p[KEY_SYSTEM_PROMPT]?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_SYSTEM_PROMPT,
                imageMaxEdgePx = (p[KEY_IMG_MAX_EDGE] ?: 1536).coerceIn(512, 4096),
                jpegQuality = (p[KEY_JPEG_QUALITY] ?: 80).coerceIn(50, 100),
                requestTimeoutSec = (p[KEY_TIMEOUT_SEC] ?: 60).coerceIn(15, 180),
                answerFontSizePx = (p[KEY_FONT_SIZE] ?: 15).coerceIn(12, 22),
                httpProxy = p[KEY_HTTP_PROXY].orEmpty().trim(),
                geminiThinkingMode = GeminiThinkingMode.fromStored(p[KEY_GEMINI_MODE]),
                lastSelectedModelDbId = p[KEY_LAST_MODEL_ID] ?: -1L,
                lastActiveSessionId = p[KEY_LAST_SESSION_ID] ?: -1L
            )
        }
        .distinctUntilChanged()

    private suspend fun <T> put(key: Preferences.Key<T>, value: T) {
        dataStore.edit { it[key] = value }
    }

    suspend fun setFloatingBallEnabled(enabled: Boolean) = put(KEY_BALL_ENABLED, enabled)
    suspend fun setBallSizeDp(sizeDp: Int) = put(KEY_BALL_SIZE, sizeDp.coerceIn(36, 56))
    suspend fun setBallAlpha(alpha: Float) = put(KEY_BALL_ALPHA, alpha.coerceIn(0.30f, 1.0f))
    suspend fun setAutoSemiHide(enabled: Boolean) = put(KEY_AUTO_SEMI_HIDE, enabled)
    suspend fun setUseAccessibilityOverlayForPopup(useA11y: Boolean) = put(KEY_POPUP_A11Y, useA11y)
    suspend fun setInstantPopupOnCropRelease(enabled: Boolean) = put(KEY_INSTANT_POPUP, enabled)
    suspend fun setDefaultSystemPrompt(prompt: String) = put(KEY_SYSTEM_PROMPT, prompt.trim())
    suspend fun setImageMaxEdgePx(maxEdgePx: Int) = put(KEY_IMG_MAX_EDGE, maxEdgePx.coerceIn(512, 4096))
    suspend fun setJpegQuality(quality: Int) = put(KEY_JPEG_QUALITY, quality.coerceIn(50, 100))
    suspend fun setRequestTimeoutSec(seconds: Int) = put(KEY_TIMEOUT_SEC, seconds.coerceIn(15, 180))
    suspend fun setAnswerFontSizePx(sizePx: Int) = put(KEY_FONT_SIZE, sizePx.coerceIn(12, 22))
    suspend fun setHttpProxy(proxy: String) = put(KEY_HTTP_PROXY, proxy.trim())
    suspend fun setGeminiThinkingMode(mode: GeminiThinkingMode) = put(KEY_GEMINI_MODE, mode.name)
    suspend fun setLastSelectedModelDbId(modelDbId: Long) = put(KEY_LAST_MODEL_ID, modelDbId)
    suspend fun setLastActiveSessionId(sessionId: Long) = put(KEY_LAST_SESSION_ID, sessionId)

    suspend fun saveDockPosition(isLandscape: Boolean, dockRight: Boolean, yFraction: Float) {
        val y = yFraction.coerceIn(0.05f, 0.92f)
        dataStore.edit {
            it[if (isLandscape) KEY_L_RIGHT else KEY_P_RIGHT] = dockRight
            it[if (isLandscape) KEY_L_Y else KEY_P_Y] = y
        }
    }

    private companion object {
        val KEY_BALL_ENABLED = booleanPreferencesKey("floating_ball_enabled")
        val KEY_BALL_SIZE = intPreferencesKey("ball_size_dp")
        val KEY_BALL_ALPHA = floatPreferencesKey("ball_alpha")
        val KEY_AUTO_SEMI_HIDE = booleanPreferencesKey("auto_semi_hide")
        val KEY_POPUP_A11Y = booleanPreferencesKey("popup_use_a11y_overlay")
        val KEY_INSTANT_POPUP = booleanPreferencesKey("instant_popup_on_release")
        val KEY_P_RIGHT = booleanPreferencesKey("portrait_dock_right")
        val KEY_P_Y = floatPreferencesKey("portrait_y_fraction")
        val KEY_L_RIGHT = booleanPreferencesKey("landscape_dock_right")
        val KEY_L_Y = floatPreferencesKey("landscape_y_fraction")
        val KEY_SYSTEM_PROMPT = stringPreferencesKey("default_system_prompt")
        val KEY_IMG_MAX_EDGE = intPreferencesKey("image_max_edge_px")
        val KEY_JPEG_QUALITY = intPreferencesKey("jpeg_quality")
        val KEY_TIMEOUT_SEC = intPreferencesKey("request_timeout_sec")
        val KEY_FONT_SIZE = intPreferencesKey("answer_font_size_px")
        val KEY_HTTP_PROXY = stringPreferencesKey("http_proxy")
        val KEY_GEMINI_MODE = stringPreferencesKey("gemini_thinking_mode")
        val KEY_LAST_MODEL_ID = longPreferencesKey("last_selected_model_db_id")
        val KEY_LAST_SESSION_ID = longPreferencesKey("last_active_session_id")
    }
}
