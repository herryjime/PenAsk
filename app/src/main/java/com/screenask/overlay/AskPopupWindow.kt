package com.screenask.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.screenask.AppContainer
import com.screenask.capture.BitmapCropper
import com.screenask.capture.ImageCompressor
import com.screenask.data.SelectableModelItem
import com.screenask.data.db.ApiProtocol
import com.screenask.data.db.ChatSessionEntity
import com.screenask.data.db.ChatTurnEntity
import com.screenask.data.db.ProviderWithModels
import com.screenask.data.prefs.AppSettings
import com.screenask.data.prefs.GeminiThinkingMode
import com.screenask.provider.ChatDelta
import com.screenask.provider.ChatRequest
import com.screenask.provider.LlmException
import com.screenask.provider.MultiTurnContextBuilder
import com.screenask.ui.components.ConversationTurnUi
import com.screenask.ui.components.MarkdownWebView
import com.screenask.ui.theme.ScreenAskTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 原地悬浮多轮追问与历史卡片窗口：
 * - 完整保留方案 A 点击外部穿透收键盘、默认 TYPE_APPLICATION_OVERLAY、防卡死返回键与无抖动键盘避让；
 * - 多轮追问：在同一张悬浮卡片里连续追问，保留前序全部问答上下文与首轮题图；
 * - 锁定当前卡片 + 右上角「+」十字按钮：不点「+」始终停留/回到当前卡片，点「+」自动保存当前卡片并新建一张悬浮卡片；
 * - 右上角「历史」按钮：平铺排开所有已保存记录，点击任意一条立刻进入查看原图与完整多轮解答并可继续追问。
 */
class AskPopupWindow(
    private val serviceContext: Context,
    private val windowManager: WindowManager,
    private val container: AppContainer,
    private val serviceScope: CoroutineScope,
    private val useAccessibilityOverlay: Boolean,
    private val onMinimize: () -> Unit,
    private val onRequestCaptureIntoCurrentCard: () -> Unit,
    private val onOpenProviderSettings: () -> Unit
) {

    private val themedContext = OverlayWindowHelper.createThemedContext(serviceContext)
    private val imm = serviceContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private var rootFrame: PopupRootFrame? = null
    private var lifecycleOwner: OverlayComposeLifecycleOwner? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var backInvokedCallback: OnBackInvokedCallback? = null
    private var composeFocusManager: FocusManager? = null

    private var isAttached: Boolean = false
    private var isWindowFocusable: Boolean = true
    private var pendingShowImeOnWindowFocus: Boolean = false
    private var actualUsingA11yOverlay: Boolean = false

    // 软键盘避让状态
    private var isAdjustedForIme: Boolean = false
    private var preImeY: Int = 0
    private var preImeHeight: Int = 0

    // 当前锁定悬浮卡片的会话与题图状态
    private var currentSessionId: Long? = null
    private var pendingSessionCreateJob: Job? = null
    private var croppedBitmapRef: Bitmap? = null
    private var previewImageState by mutableStateOf<ImageBitmap?>(null)
    private var imageDimensionLabel by mutableStateOf("")
    private var draftQuestion by mutableStateOf("")
    private var isCardFocusedUiState by mutableStateOf(true)
    private var showFullImagePreview by mutableStateOf(false)
    private var showModelPickerSheet by mutableStateOf(false)
    private var showHistoryGallery by mutableStateOf(false)

    // 多轮对话与流式状态
    private val turnsList = mutableStateListOf<ConversationTurnUi>()
    private var streamJob: Job? = null
    private var tickerJob: Job? = null
    private var activePendingTurnKey: String? = null
    private var isStreaming by mutableStateOf(false)
    private var waitingStageLabel by mutableStateOf("")
    private var waitingElapsedSec by mutableStateOf(0)
    private var errorMessage by mutableStateOf<String?>(null)
    private var errorSuggestsConfig by mutableStateOf(false)
    private var lastFailedPrompt by mutableStateOf("")
    private var visionNoticeBanner by mutableStateOf<String?>(null)
    private var activeModelTitle by mutableStateOf("")
    private var selectedModelDbIdOverride by mutableStateOf<Long?>(null)

    val isShowing: Boolean get() = isAttached

    /** 当前是否存在活跃中的悬浮卡片（有题图、有会话记录、或已打开空白新卡片） */
    val hasActiveCard: Boolean
        get() = currentSessionId != null ||
            (croppedBitmapRef != null && croppedBitmapRef?.isRecycled == false) ||
            turnsList.isNotEmpty() ||
            isAttached

    /**
     * 以新截取的题目图开启一张全新的悬浮卡片并立刻落库
     */
    fun openNewCardWithBitmap(croppedBitmap: Bitmap) {
        cancelStreamingAndKeepPartial()
        pendingSessionCreateJob?.cancel()
        detachWindowOnly()
        replaceActiveBitmapSafely(croppedBitmap)

        currentSessionId = null
        turnsList.clear()
        draftQuestion = ""
        lastFailedPrompt = ""
        showFullImagePreview = false
        showModelPickerSheet = false
        showHistoryGallery = false
        waitingStageLabel = ""
        waitingElapsedSec = 0
        errorMessage = null
        errorSuggestsConfig = false
        visionNoticeBanner = null
        activeModelTitle = ""

        attachWindow()

        // 立刻将题图持久化到历史记录，确保切走或重启也不丢失
        pendingSessionCreateJob = serviceScope.launch {
            val saved = container.historyRepository.createSession(
                title = "题目截屏",
                imageBitmap = croppedBitmap
            )
            currentSessionId = saved.id
            container.settingsDataStore.setLastActiveSessionId(saved.id)
        }
    }

    /**
     * 为当前悬浮卡片挂载/更换刚截取的新题图（用于点击「+」新建空白卡片后再点「框选题目」）
     */
    fun attachCapturedBitmapToCurrentCard(croppedBitmap: Bitmap) {
        replaceActiveBitmapSafely(croppedBitmap)
        showHistoryGallery = false
        showFullImagePreview = false
        errorMessage = null
        if (!isAttached) {
            attachWindow()
        }

        val prevJob = pendingSessionCreateJob
        pendingSessionCreateJob = serviceScope.launch {
            prevJob?.join()
            val existingId = currentSessionId
            if (existingId != null) {
                container.historyRepository.updateSessionImage(existingId, croppedBitmap)
                container.settingsDataStore.setLastActiveSessionId(existingId)
            } else {
                val created = container.historyRepository.createSession(
                    title = turnsList.firstOrNull()?.userPrompt?.take(36) ?: "题目截屏",
                    imageBitmap = croppedBitmap,
                    lastModelName = activeModelTitle
                )
                currentSessionId = created.id
                container.settingsDataStore.setLastActiveSessionId(created.id)
            }
        }
    }

    /**
     * 点击右上角「+」十字按钮：自动保留当前历史记录，原地创建一张全新的空白悬浮卡片
     */
    fun createFreshBlankCard() {
        cancelStreamingAndKeepPartial()
        pendingSessionCreateJob?.cancel()
        pendingSessionCreateJob = null
        replaceActiveBitmapSafely(null)

        currentSessionId = null
        turnsList.clear()
        draftQuestion = ""
        lastFailedPrompt = ""
        showFullImagePreview = false
        showModelPickerSheet = false
        showHistoryGallery = false
        waitingStageLabel = ""
        waitingElapsedSec = 0
        errorMessage = null
        errorSuggestsConfig = false
        visionNoticeBanner = null
        activeModelTitle = ""

        serviceScope.launch {
            container.settingsDataStore.setLastActiveSessionId(-1L)
        }

        if (!isAttached) {
            attachWindow()
        }
        Toast.makeText(serviceContext, "已创建新悬浮卡片（原记录已自动保存在「历史」中）", Toast.LENGTH_SHORT).show()
    }

    /**
     * 从历史记录中打开指定会话（还原其保存的题图与全部多轮问答，且支持继续追问）
     */
    fun openSavedSessionById(sessionId: Long, showWindowIfHidden: Boolean = true) {
        cancelStreamingAndKeepPartial()
        serviceScope.launch {
            val full = container.historyRepository.getSessionWithTurns(sessionId)
            if (full == null) {
                if (showWindowIfHidden) {
                    Toast.makeText(serviceContext, "该历史记录不存在或已被删除", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            val loadedBitmap = if (full.session.imagePath.isNotBlank()) {
                container.historyRepository.loadFullImage(full.session.imagePath)
            } else {
                null
            }

            replaceActiveBitmapSafely(loadedBitmap)
            currentSessionId = full.session.id
            activeModelTitle = full.session.lastModelName
            turnsList.clear()
            full.sortedTurns.forEach { entity ->
                turnsList.add(
                    ConversationTurnUi(
                        key = "db_${entity.id}",
                        userPrompt = entity.userPrompt,
                        reasoning = entity.reasoningText,
                        answer = entity.answerText,
                        modelName = entity.modelDisplayName
                    )
                )
            }
            draftQuestion = ""
            lastFailedPrompt = ""
            errorMessage = null
            errorSuggestsConfig = false
            visionNoticeBanner = null
            showFullImagePreview = false
            showModelPickerSheet = false
            showHistoryGallery = false

            container.settingsDataStore.setLastActiveSessionId(full.session.id)
            if (showWindowIfHidden && !isAttached) {
                attachWindow()
            }
        }
    }

    /**
     * 重新展开被收起的当前悬浮卡片（不离开原对话）
     */
    fun restoreCurrentCard(): Boolean {
        if (isAttached) return true
        if (!hasActiveCard) return false
        croppedBitmapRef?.let { bmp ->
            if (!bmp.isRecycled) {
                previewImageState = bmp.asImageBitmap()
            }
        }
        attachWindow()
        return true
    }

    /**
     * 收起悬浮卡片窗口，保留当前会话（含生成中的任务）不离开
     */
    fun hideForMinimize() {
        hideSoftKeyboard()
        detachWindowOnly()
    }

    /**
     * 仅在无障碍服务销毁时彻底释放全部窗口与内存
     */
    fun destroyCompletely() {
        cancelStreamingAndKeepPartial()
        hideSoftKeyboard()
        detachWindowOnly()
        val old = croppedBitmapRef
        previewImageState = null
        croppedBitmapRef = null
        BitmapCropper.safeRecycle(old)
        turnsList.clear()
        currentSessionId = null
    }

    fun onConfigurationChanged() {
        if (!isAttached) return
        val params = windowParams ?: return
        val bounds = windowManager.maximumWindowMetrics.bounds
        val insets = getSystemBarInsets()
        val maxW = (bounds.width() - dpToPx(24f)).coerceAtLeast(dpToPx(280f))
        val maxH = ((bounds.height() - insets.top - insets.bottom) * 0.82f).roundToInt()
            .coerceAtLeast(dpToPx(280f))

        params.width = params.width.coerceIn(dpToPx(320f), maxW)
        params.height = params.height.coerceIn(dpToPx(320f), maxH)
        params.x = params.x.coerceIn(dpToPx(8f), (bounds.width() - params.width - dpToPx(8f)).coerceAtLeast(dpToPx(8f)))
        params.y = params.y.coerceIn(
            insets.top + dpToPx(8f),
            (bounds.height() - insets.bottom - params.height - dpToPx(8f)).coerceAtLeast(insets.top + dpToPx(8f))
        )
        isAdjustedForIme = false
        safeUpdateLayout()
    }

    /**
     * 安全替换当前预览题图，延迟一帧回收旧图，防止切换历史记录瞬间 Compose 绘制已回收 Bitmap
     */
    private fun replaceActiveBitmapSafely(newBitmap: Bitmap?) {
        val oldBitmap = croppedBitmapRef
        croppedBitmapRef = newBitmap
        if (newBitmap != null && !newBitmap.isRecycled) {
            previewImageState = newBitmap.asImageBitmap()
            imageDimensionLabel = "${newBitmap.width} × ${newBitmap.height} px"
        } else {
            previewImageState = null
            imageDimensionLabel = ""
        }
        if (oldBitmap != null && oldBitmap !== newBitmap && !oldBitmap.isRecycled) {
            val host = rootFrame
            if (host != null && host.isAttachedToWindow) {
                host.post { BitmapCropper.safeRecycle(oldBitmap) }
            } else {
                BitmapCropper.safeRecycle(oldBitmap)
            }
        }
    }

    private fun cancelStreamingAndKeepPartial() {
        val pendingKey = activePendingTurnKey
        activePendingTurnKey = null
        if (pendingKey != null) {
            val idx = turnsList.indexOfFirst { it.key == pendingKey }
            if (idx >= 0 && turnsList[idx].answer.isBlank() && turnsList[idx].reasoning.isBlank()) {
                turnsList.removeAt(idx)
            }
        }
        streamJob?.cancel()
        streamJob = null
        tickerJob?.cancel()
        tickerJob = null
        isStreaming = false
    }

    /**
     * 发送首轮提问或多轮追问（始终在当前悬浮卡片内追加轮次，并同步写入历史数据库）
     */
    private fun submitFollowUpQuestion(
        promptText: String,
        selectedItem: SelectableModelItem?
    ) {
        val trimmedPrompt = promptText.trim().ifEmpty { DEFAULT_ASK_PROMPT }
        if (selectedItem == null) {
            errorMessage = "尚未配置可用模型，请先添加 Google Gemini 或 OpenAI 兼容供应商"
            errorSuggestsConfig = true
            return
        }

        cancelStreamingAndKeepPartial()
        showHistoryGallery = false
        lastFailedPrompt = trimmedPrompt
        isStreaming = true
        waitingStageLabel = "正在准备多轮上下文…"
        waitingElapsedSec = 0
        errorMessage = null
        errorSuggestsConfig = false
        visionNoticeBanner = null

        val modelTitle = "${selectedItem.model.displayName} · ${selectedItem.provider.name}"
        activeModelTitle = modelTitle

        // 发送后自动收起软键盘，让出最大公式阅读视野
        composeFocusManager?.clearFocus(force = true)
        hideSoftKeyboard()

        // 取出之前已完成的全部轮次作为多轮上下文
        val priorTurnsSnapshot = turnsList.toList()
        val newTurnIndex = priorTurnsSnapshot.size
        val localTurnKey = "turn_${System.currentTimeMillis()}_$newTurnIndex"
        activePendingTurnKey = localTurnKey
        turnsList.add(
            ConversationTurnUi(
                key = localTurnKey,
                userPrompt = trimmedPrompt,
                reasoning = "",
                answer = "",
                modelName = selectedItem.model.displayName
            )
        )

        val myTickerJob = serviceScope.launch {
            while (isStreaming) {
                delay(1000L)
                waitingElapsedSec += 1
            }
        }
        tickerJob = myTickerJob

        streamJob = serviceScope.launch {
            val myStreamJob = coroutineContext[Job]
            var persistedTurn: ChatTurnEntity? = null
            val reasoningSb = StringBuilder()
            val answerSb = StringBuilder()

            fun removeLocalEmptySlot() {
                if (activePendingTurnKey == localTurnKey) {
                    activePendingTurnKey = null
                }
                val idx = turnsList.indexOfFirst { it.key == localTurnKey }
                if (idx >= 0) {
                    turnsList.removeAt(idx)
                }
            }

            fun deleteEmptyPersistedTurnAsync() {
                val turnEntity = persistedTurn ?: return
                persistedTurn = null
                serviceScope.launch {
                    container.historyRepository.deleteTurn(turnEntity)
                }
            }

            fun savePartialPersistedTurnAsync() {
                val turnEntity = persistedTurn ?: return
                serviceScope.launch {
                    container.historyRepository.updateTurnResult(
                        turn = turnEntity,
                        reasoningText = reasoningSb.toString(),
                        answerText = answerSb.toString(),
                        modelDisplayName = selectedItem.model.displayName
                    )
                }
            }

            try {
                pendingSessionCreateJob?.join()
                val settings = container.settingsDataStore.settingsFlow.first()
                container.settingsDataStore.setLastSelectedModelDbId(selectedItem.model.id)

                // 确保当前悬浮卡片已落库成一条独立历史记录
                val sourceBitmap = croppedBitmapRef?.takeIf { !it.isRecycled }
                val sessionId = currentSessionId ?: run {
                    val created = container.historyRepository.createSession(
                        title = trimmedPrompt.take(36),
                        imageBitmap = sourceBitmap,
                        lastModelName = modelTitle
                    )
                    currentSessionId = created.id
                    container.settingsDataStore.setLastActiveSessionId(created.id)
                    created.id
                }

                persistedTurn = container.historyRepository.appendTurn(
                    sessionId = sessionId,
                    turnIndex = newTurnIndex,
                    userPrompt = trimmedPrompt,
                    modelDisplayName = selectedItem.model.displayName
                )

                val imagesToSend = if (sourceBitmap != null) {
                    if (selectedItem.model.supportsVision) {
                        val encoded = ImageCompressor.compressToJpegBase64(
                            source = sourceBitmap,
                            maxEdgePx = settings.imageMaxEdgePx,
                            jpegQuality = settings.jpegQuality
                        )
                        val kb = (encoded.sizeBytes / 1024).coerceAtLeast(1)
                        val modeHint = if (selectedItem.provider.apiProtocol == ApiProtocol.GEMINI_NATIVE) {
                            " · ${settings.geminiThinkingMode.shortLabel}"
                        } else {
                            ""
                        }
                        val roundHint = if (newTurnIndex > 0) "第 ${newTurnIndex + 1} 轮追问 · " else ""
                        waitingStageLabel = "${roundHint}题图 ${kb}KB$modeHint · 等待首字…"
                        listOf(encoded)
                    } else {
                        waitingStageLabel = "正在请求纯文本模型…"
                        if (container.ocrEngine.isAvailable) {
                            val ocrText = container.ocrEngine.recognizeText(sourceBitmap).getOrNull()
                            visionNoticeBanner = if (!ocrText.isNullOrBlank()) {
                                "当前模型不支持图片，已自动 OCR 识别文字发送"
                            } else {
                                "当前模型不支持图片输入，将仅按文字提问"
                            }
                        } else {
                            visionNoticeBanner =
                                "该模型接口本身为纯文本（不支持看图），轻量版暂未内置离线 OCR；看图解题请切换带 👁️ 标识的视觉模型"
                        }
                        emptyList()
                    }
                } else {
                    val roundHint = if (newTurnIndex > 0) "第 ${newTurnIndex + 1} 轮追问 · " else ""
                    waitingStageLabel = "${roundHint}等待首字输出…"
                    emptyList()
                }

                val systemPrompt = selectedItem.model.systemPromptOverride
                    .takeIf { it.isNotBlank() }
                    ?: settings.defaultSystemPrompt

                val fullMessages = MultiTurnContextBuilder.buildMessages(
                    previousTurns = priorTurnsSnapshot,
                    newUserPrompt = trimmedPrompt,
                    questionImages = imagesToSend
                )

                val chatRequest = ChatRequest(
                    modelId = selectedItem.model.modelId,
                    systemPrompt = systemPrompt,
                    messages = fullMessages,
                    temperature = selectedItem.model.temperature,
                    maxTokens = selectedItem.model.maxTokens,
                    thinkingMode = settings.geminiThinkingMode
                )

                val flow = container.providerRepository.streamChat(
                    provider = selectedItem.provider,
                    model = selectedItem.model,
                    request = chatRequest
                )

                flow.collect { delta ->
                    if (tickerJob === myTickerJob) {
                        myTickerJob.cancel()
                        tickerJob = null
                    }
                    when (delta) {
                        is ChatDelta.Reasoning -> reasoningSb.append(delta.text)
                        is ChatDelta.Content -> answerSb.append(delta.text)
                    }
                    val idx = turnsList.indexOfFirst { it.key == localTurnKey }
                    if (idx >= 0) {
                        turnsList[idx] = turnsList[idx].copy(
                            reasoning = reasoningSb.toString(),
                            answer = answerSb.toString()
                        )
                    }
                }

                if (answerSb.isEmpty() && reasoningSb.isEmpty()) {
                    if (streamJob === myStreamJob) {
                        errorMessage = "模型未返回任何内容，请检查模型 ID 或稍后重试"
                        errorSuggestsConfig = true
                    }
                    removeLocalEmptySlot()
                    persistedTurn?.let { turnEntity ->
                        persistedTurn = null
                        container.historyRepository.deleteTurn(turnEntity)
                    }
                } else {
                    persistedTurn?.let { turnEntity ->
                        container.historyRepository.updateTurnResult(
                            turn = turnEntity,
                            reasoningText = reasoningSb.toString(),
                            answerText = answerSb.toString(),
                            modelDisplayName = selectedItem.model.displayName
                        )
                    }
                }
            } catch (e: CancellationException) {
                // 用户手动点停止、连点重发或新建卡片：已有部分内容则保存，若为空则彻底删掉空白轮次
                if (answerSb.isNotEmpty() || reasoningSb.isNotEmpty()) {
                    savePartialPersistedTurnAsync()
                } else {
                    removeLocalEmptySlot()
                    deleteEmptyPersistedTurnAsync()
                }
            } catch (e: LlmException) {
                if (streamJob === myStreamJob) {
                    errorMessage = e.userMessage
                    errorSuggestsConfig = e.shouldPromptConfigEdit
                }
                if (answerSb.isEmpty() && reasoningSb.isEmpty()) {
                    removeLocalEmptySlot()
                    deleteEmptyPersistedTurnAsync()
                } else {
                    savePartialPersistedTurnAsync()
                }
            } catch (e: Exception) {
                if (streamJob === myStreamJob) {
                    errorMessage = "请求异常：${e.localizedMessage ?: "未知错误"}"
                    errorSuggestsConfig = false
                }
                if (answerSb.isEmpty() && reasoningSb.isEmpty()) {
                    removeLocalEmptySlot()
                    deleteEmptyPersistedTurnAsync()
                } else {
                    savePartialPersistedTurnAsync()
                }
            } finally {
                // 始终停掉本任务对应的计时器；但仅当自己仍是当前活跃任务时才重置全局流式状态，避免连点竞态错乱
                myTickerJob.cancel()
                if (activePendingTurnKey == localTurnKey) {
                    activePendingTurnKey = null
                }
                if (streamJob === myStreamJob) {
                    if (tickerJob === myTickerJob) {
                        tickerJob = null
                    }
                    isStreaming = false
                    streamJob = null
                }
            }
        }
    }

    private fun copyAllMarkdown() {
        val text = turnsList.joinToString("\n\n---\n\n") { turn ->
            buildString {
                if (turn.userPrompt.isNotBlank()) {
                    append("**问：** ").append(turn.userPrompt).append("\n\n")
                }
                append(turn.answer)
            }
        }.trim()
        if (text.isEmpty()) return
        val cm = serviceContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("笔问 解答", text))
        Toast.makeText(serviceContext, "已复制全部多轮 Markdown 解答到剪贴板", Toast.LENGTH_SHORT).show()
    }

    private fun attachWindow() {
        val windowType = resolvePopupWindowType()
        actualUsingA11yOverlay = (windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)

        val bounds = windowManager.maximumWindowMetrics.bounds
        val insets = getSystemBarInsets()
        val isLandscape = bounds.width() > bounds.height()

        val defaultWidth = if (isLandscape) {
            dpToPx(470f).coerceAtMost(bounds.width() - dpToPx(32f))
        } else {
            dpToPx(410f).coerceAtMost(bounds.width() - dpToPx(24f))
        }
        val usableHeight = (bounds.height() - insets.top - insets.bottom).coerceAtLeast(dpToPx(380f))
        val defaultHeight = minOf(dpToPx(640f), (usableHeight * 0.78f).roundToInt())
            .coerceAtLeast(dpToPx(340f))

        val initialX = if (isLandscape) {
            (bounds.width() - defaultWidth - dpToPx(24f)).coerceAtLeast(dpToPx(12f))
        } else {
            ((bounds.width() - defaultWidth) / 2).coerceAtLeast(dpToPx(12f))
        }
        val initialY = (insets.top + dpToPx(20f))
            .coerceAtMost((bounds.height() - insets.bottom - defaultHeight - dpToPx(16f)).coerceAtLeast(insets.top + dpToPx(12f)))

        isWindowFocusable = true
        isCardFocusedUiState = true
        isAdjustedForIme = false
        pendingShowImeOnWindowFocus = false

        val params = WindowManager.LayoutParams(
            defaultWidth,
            defaultHeight,
            windowType,
            buildWindowFlags(focusable = true),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
        }
        windowParams = params

        val owner = OverlayComposeLifecycleOwner()
        owner.onCreate()
        lifecycleOwner = owner

        val composeView = OverlayWindowHelper.createComposeView(themedContext, owner) {
            ScreenAskTheme {
                AskPopupContent()
            }
        }

        val root = PopupRootFrame(themedContext).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            addView(
                composeView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        owner.attachToView(root)
        setupImeInsetsListener(root)
        rootFrame = root

        try {
            windowManager.addView(root, params)
            owner.onResume()
            isAttached = true
            registerPredictiveBackHandler(root)
        } catch (e: Exception) {
            if (params.type != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                params.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                actualUsingA11yOverlay = true
                try {
                    windowManager.addView(root, params)
                    owner.onResume()
                    isAttached = true
                    registerPredictiveBackHandler(root)
                } catch (_: Exception) {
                    owner.onDestroy()
                    lifecycleOwner = null
                    rootFrame = null
                    windowParams = null
                    Toast.makeText(serviceContext, "悬浮窗创建失败，请检查悬浮窗与无障碍权限", Toast.LENGTH_SHORT).show()
                }
            } else {
                owner.onDestroy()
                lifecycleOwner = null
                rootFrame = null
                windowParams = null
                Toast.makeText(serviceContext, "悬浮窗创建失败：${e.localizedMessage}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun detachWindowOnly() {
        composeFocusManager = null
        val root = rootFrame
        if (root != null) {
            unregisterPredictiveBackHandler(root)
            ViewCompat.setOnApplyWindowInsetsListener(root, null)
        }
        lifecycleOwner?.onDestroy()
        lifecycleOwner = null
        OverlayWindowHelper.safeRemoveView(windowManager, root)
        rootFrame = null
        windowParams = null
        isAttached = false
        isAdjustedForIme = false
        pendingShowImeOnWindowFocus = false
    }

    private fun resolvePopupWindowType(): Int {
        if (useAccessibilityOverlay) {
            return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        return if (Settings.canDrawOverlays(serviceContext)) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            Toast.makeText(
                serviceContext,
                "未授权悬浮窗权限，已临时使用无障碍浮层；建议开启悬浮窗权限以防遮挡软键盘",
                Toast.LENGTH_LONG
            ).show()
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
    }

    private fun buildWindowFlags(focusable: Boolean): Int {
        val base = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        return if (focusable) base else (base or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    private fun setWindowFocusable(focusable: Boolean) {
        if (isWindowFocusable == focusable) return
        val params = windowParams ?: return
        isWindowFocusable = focusable
        isCardFocusedUiState = focusable
        params.flags = buildWindowFlags(focusable)
        safeUpdateLayout()
        if (!focusable) {
            pendingShowImeOnWindowFocus = false
            composeFocusManager?.clearFocus(force = true)
            rootFrame?.clearFocus()
            hideSoftKeyboard()
        }
    }

    private fun hideSoftKeyboard() {
        val view = rootFrame ?: return
        val token = view.windowToken ?: return
        imm.hideSoftInputFromWindow(token, 0)
    }

    private fun requestSoftKeyboard() {
        val root = rootFrame ?: return
        if (!isWindowFocusable) {
            pendingShowImeOnWindowFocus = true
            setWindowFocusable(true)
            return
        }
        if (root.hasWindowFocus()) {
            val target = root.findFocus() ?: root
            target.post { imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT) }
        } else {
            pendingShowImeOnWindowFocus = true
        }
    }

    private fun setupImeInsetsListener(root: View) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val params = windowParams ?: return@setOnApplyWindowInsetsListener insets
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            val imeOverlap = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val statusTop = getSystemBarInsets().top

            if (imeVisible && imeOverlap > 0) {
                if (!isAdjustedForIme) {
                    preImeY = params.y
                    preImeHeight = params.height
                    isAdjustedForIme = true
                }
                val minY = statusTop + dpToPx(8f)
                val targetY = params.y - imeOverlap - dpToPx(8f)
                if (targetY >= minY) {
                    params.y = targetY
                } else {
                    val shortage = minY - targetY
                    params.y = minY
                    params.height = (params.height - shortage).coerceAtLeast(dpToPx(240f))
                }
                safeUpdateLayout()
            } else if (!imeVisible && isAdjustedForIme) {
                isAdjustedForIme = false
                val bounds = windowManager.maximumWindowMetrics.bounds
                val navBottom = getSystemBarInsets().bottom
                params.height = preImeHeight.coerceAtMost(bounds.height() - statusTop - navBottom - dpToPx(16f))
                params.y = preImeY.coerceIn(
                    statusTop + dpToPx(8f),
                    (bounds.height() - navBottom - params.height - dpToPx(8f)).coerceAtLeast(statusTop + dpToPx(8f))
                )
                safeUpdateLayout()
            }
            insets
        }
    }

    private fun dragWindowBy(dx: Float, dy: Float) {
        val params = windowParams ?: return
        val bounds = windowManager.maximumWindowMetrics.bounds
        val insets = getSystemBarInsets()
        val margin = dpToPx(8f)
        val maxX = (bounds.width() - params.width - margin).coerceAtLeast(margin)
        val minY = insets.top + margin
        val maxY = (bounds.height() - insets.bottom - dpToPx(64f)).coerceAtLeast(minY)

        params.x = (params.x + dx.roundToInt()).coerceIn(margin, maxX)
        params.y = (params.y + dy.roundToInt()).coerceIn(minY, maxY)
        if (isAdjustedForIme) preImeY = params.y
        safeUpdateLayout()
    }

    private fun resizeWindowBy(dx: Float, dy: Float) {
        val params = windowParams ?: return
        val bounds = windowManager.maximumWindowMetrics.bounds
        val insets = getSystemBarInsets()
        val maxW = (bounds.width() - params.x - dpToPx(8f)).coerceAtLeast(dpToPx(300f))
        val maxH = (bounds.height() - params.y - insets.bottom - dpToPx(8f)).coerceAtLeast(dpToPx(260f))

        params.width = (params.width + dx.roundToInt()).coerceIn(dpToPx(300f), maxW)
        params.height = (params.height + dy.roundToInt()).coerceIn(dpToPx(260f), maxH)
        if (isAdjustedForIme) preImeHeight = params.height
        safeUpdateLayout()
    }

    private fun handleBackAction(): Boolean {
        if (showFullImagePreview) {
            showFullImagePreview = false
            return true
        }
        if (showModelPickerSheet) {
            showModelPickerSheet = false
            return true
        }
        if (showHistoryGallery) {
            showHistoryGallery = false
            return true
        }
        if (isWindowFocusable) {
            setWindowFocusable(false)
            return true
        }
        return false
    }

    private fun registerPredictiveBackHandler(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = OnBackInvokedCallback { handleBackAction() }
            backInvokedCallback = callback
            view.findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback
            )
        }
    }

    private fun unregisterPredictiveBackHandler(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback?.let { cb ->
                try {
                    view.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(cb)
                } catch (_: Exception) {
                }
            }
            backInvokedCallback = null
        }
    }

    private fun safeUpdateLayout() {
        val root = rootFrame ?: return
        val params = windowParams ?: return
        if (!isAttached || !root.isAttachedToWindow) return
        try {
            windowManager.updateViewLayout(root, params)
        } catch (_: Exception) {
        }
    }

    private fun getSystemBarInsets(): android.graphics.Insets {
        return windowManager.currentWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
    }

    private fun dpToPx(dp: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            serviceContext.resources.displayMetrics
        ).roundToInt()
    }

    private inner class PopupRootFrame(context: Context) : FrameLayout(context) {

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> {
                    showModelPickerSheet = false
                    setWindowFocusable(false)
                    return false
                }

                MotionEvent.ACTION_DOWN -> {
                    if (!isWindowFocusable) {
                        setWindowFocusable(true)
                    }
                }
            }
            return super.dispatchTouchEvent(ev)
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (hasWindowFocus && pendingShowImeOnWindowFocus) {
                pendingShowImeOnWindowFocus = false
                val target = findFocus() ?: this
                target.post { imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT) }
            }
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                if (handleBackAction()) return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    @Composable
    private fun AskPopupContent() {
        composeFocusManager = LocalFocusManager.current
        val providersWithModels by container.providerRepository.providersWithModelsFlow
            .collectAsState(initial = emptyList())
        val settings by container.settingsDataStore.settingsFlow
            .collectAsState(initial = AppSettings())
        val historySessions by container.historyRepository.allSessionsFlow
            .collectAsState(initial = emptyList())

        val enabledGroups = remember(providersWithModels) {
            providersWithModels
                .filter { it.provider.enabled && it.provider.apiProtocol != ApiProtocol.ANTHROPIC_NATIVE }
                .mapNotNull { group ->
                    val enabledModels = group.sortedModels.filter { it.enabled }
                    if (enabledModels.isEmpty()) null else group.copy(models = enabledModels)
                }
        }
        val flatModels = remember(enabledGroups) {
            enabledGroups.flatMap { group ->
                group.models.map { SelectableModelItem(group.provider, it) }
            }
        }

        val effectiveModelId = selectedModelDbIdOverride ?: settings.lastSelectedModelDbId
        val selectedItem = remember(flatModels, effectiveModelId) {
            flatModels.firstOrNull { it.model.id == effectiveModelId }
                ?: flatModels.firstOrNull { it.model.supportsVision }
                ?: flatModels.firstOrNull()
        }

        val quickPrompts = remember {
            listOf(
                "讲解这道题",
                "只给思路，不直接给答案",
                "只给最终答案",
                "检查我的手写步骤哪里错了",
                "翻译并解释"
            )
        }

        val turnsSnapshot = turnsList.toList()
        val hasTurns = turnsSnapshot.isNotEmpty()
        val latestTurn = turnsSnapshot.lastOrNull()
        val isWaitingFirstToken = isStreaming &&
            latestTurn != null &&
            latestTurn.answer.isEmpty() &&
            latestTurn.reasoning.isEmpty()

        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // 1. 顶部拖拽标题栏：保留「历史」入口 + 醒目「+」十字新建卡片按钮 + 「收起」
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                            .pointerInput(Unit) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    dragWindowBy(dragAmount.x, dragAmount.y)
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .width(24.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (showHistoryGallery) {
                                    "历史记录（共 ${historySessions.size} 条）"
                                } else {
                                    activeModelTitle.ifBlank { "笔问 · 新悬浮卡片" }
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    append(if (actualUsingA11yOverlay) "无障碍层" else "悬浮窗")
                                    append(" · ")
                                    append(if (turnsSnapshot.isNotEmpty()) "已 ${turnsSnapshot.size} 轮" else "当前卡片")
                                    append(" · ")
                                    append(if (isCardFocusedUiState) "聚焦态" else "笔记穿透态")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // 右上角「历史」按钮（点开平铺查看所有保存的卡片）
                        Surface(
                            modifier = Modifier.clickable {
                                showModelPickerSheet = false
                                showHistoryGallery = !showHistoryGallery
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = if (showHistoryGallery) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.8f)
                            }
                        ) {
                            Text(
                                text = if (showHistoryGallery) "返回" else "历史",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (showHistoryGallery) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        // 右上角「+」十字按钮：只有点击这里才会离开当前卡片并新建悬浮卡片
                        Surface(
                            modifier = Modifier
                                .size(30.dp)
                                .clickable { createFreshBlankCard() },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "新建悬浮卡片",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(4.dp))

                        // 收起到悬浮球（不离开当前卡片，下次点悬浮球直接回到这里）
                        TextButton(
                            onClick = onMinimize,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text("收起", fontSize = 12.sp)
                        }
                    }

                    HorizontalDivider()

                    // 2. 主内容区：要么展示「平铺排开的历史记录墙」，要么展示「当前悬浮卡片多轮追问」
                    if (showHistoryGallery) {
                        HistoryGalleryPanel(
                            sessions = historySessions,
                            activeSessionId = currentSessionId,
                            onSelectSession = { session ->
                                openSavedSessionById(session.id, showWindowIfHidden = true)
                            },
                            onDeleteSession = { session ->
                                serviceScope.launch {
                                    container.historyRepository.deleteSession(session)
                                    if (currentSessionId == session.id) {
                                        currentSessionId = null
                                        container.settingsDataStore.setLastActiveSessionId(-1L)
                                    }
                                }
                            },
                            onNewCard = { createFreshBlankCard() },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    } else {
                        // 题目缩略图区
                        val previewImg = previewImageState
                        if (previewImg != null) {
                            if (!hasTurns) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                        .clickable { showFullImagePreview = true },
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "当前题图（点击放大核对）",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text(
                                                    text = imageDimensionLabel,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Text(
                                                    text = "重截",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.clickable {
                                                        onRequestCaptureIntoCurrentCard()
                                                    }
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Image(
                                            bitmap = previewImg,
                                            contentDescription = "裁剪后的题目图片",
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 80.dp, max = 152.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(Color(0xFF111318)),
                                            contentScale = ContentScale.Fit
                                        )
                                    }
                                }
                            } else {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { showFullImagePreview = true }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Image(
                                        bitmap = previewImg,
                                        contentDescription = "题图缩略图",
                                        modifier = Modifier
                                            .size(width = 52.dp, height = 34.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xFF111318)),
                                        contentScale = ContentScale.Crop
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = turnsSnapshot.firstOrNull()?.userPrompt ?: "题目截图",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "$imageDimensionLabel · 点击放大原题",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (!isStreaming) {
                                        TextButton(
                                            onClick = { copyAllMarkdown() },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text("复制", fontSize = 12.sp)
                                        }
                                    } else {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(15.dp),
                                            strokeWidth = 2.dp
                                        )
                                        TextButton(
                                            onClick = { cancelStreamingAndKeepPartial() },
                                            colors = ButtonDefaults.textButtonColors(
                                                contentColor = MaterialTheme.colorScheme.error
                                            ),
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text("停止", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                                HorizontalDivider()
                            }
                        } else if (hasTurns) {
                            // 纯文字对话顶栏小条（方便补充截屏或一键复制）
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                TextButton(
                                    onClick = { onRequestCaptureIntoCurrentCard() },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("📷 补截题图", fontSize = 12.sp)
                                }
                                if (isStreaming) {
                                    TextButton(
                                        onClick = { cancelStreamingAndKeepPartial() },
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error
                                        ),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text("停止", fontSize = 12.sp)
                                    }
                                } else {
                                    TextButton(
                                        onClick = { copyAllMarkdown() },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text("复制全部", fontSize = 12.sp)
                                    }
                                }
                            }
                            HorizontalDivider()
                        }

                        // 快捷提示词横向滚动条
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            quickPrompts.forEach { prompt ->
                                AssistChip(
                                    onClick = { submitFollowUpQuestion(prompt, selectedItem) },
                                    label = { Text(prompt, fontSize = 12.sp) }
                                )
                            }
                        }

                        visionNoticeBanner?.let { notice ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 2.dp),
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                            ) {
                                Text(
                                    text = notice,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }

                        // 主内容区：未配置模型 / 错误提示 / 多轮离线公式 WebView / 空白新卡片截屏入口
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        ) {
                            when {
                                flatModels.isEmpty() -> {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.Center,
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Text(
                                            text = "还没有配置 AI 供应商与模型",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = "请先前往配置页面添加智谱 / 通义千问 / DeepSeek / Google Gemini 等模型。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.height(12.dp))
                                        Button(onClick = {
                                            onMinimize()
                                            onOpenProviderSettings()
                                        }) {
                                            Text("去配置模型与 API Key")
                                        }
                                    }
                                }

                                errorMessage != null && turnsSnapshot.isEmpty() -> {
                                    ErrorBannerCard(
                                        message = errorMessage!!,
                                        suggestConfig = errorSuggestsConfig,
                                        onRetry = { submitFollowUpQuestion(lastFailedPrompt, selectedItem) },
                                        onGoConfig = {
                                            onMinimize()
                                            onOpenProviderSettings()
                                        }
                                    )
                                }

                                hasTurns -> {
                                    Column(modifier = Modifier.fillMaxSize()) {
                                        MarkdownWebView(
                                            turns = turnsSnapshot,
                                            isStreaming = isStreaming,
                                            fontSizePx = settings.answerFontSizePx,
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxWidth()
                                        )

                                        if (isWaitingFirstToken) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(15.dp),
                                                    strokeWidth = 2.dp
                                                )
                                                Text(
                                                    text = "${waitingStageLabel.ifBlank { "等待模型首字输出…" }}（${waitingElapsedSec}s）",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }

                                        errorMessage?.let { midErr ->
                                            Surface(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                                shape = RoundedCornerShape(10.dp),
                                                color = MaterialTheme.colorScheme.errorContainer
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.SpaceBetween
                                                ) {
                                                    Text(
                                                        text = midErr,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    TextButton(onClick = {
                                                        submitFollowUpQuestion(lastFailedPrompt, selectedItem)
                                                    }) {
                                                        Text("重试", fontSize = 12.sp)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                previewImg == null -> {
                                    // 点击右上角「+」新建出的空白悬浮卡片：可一键框选新题目，也可直接文字提问
                                    Column(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(18.dp),
                                        verticalArrangement = Arrangement.Center,
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Text(
                                            text = "新悬浮卡片已就绪",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = "你可以直接框选屏幕上的新题目，或在下方输入文字提问；未点右上角「+」前会始终留在当前卡片。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.height(14.dp))
                                        Button(onClick = { onRequestCaptureIntoCurrentCard() }) {
                                            Text("📷 框选屏幕题目")
                                        }
                                    }
                                }

                                else -> {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(14.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "点击上方快捷提示词，或在下方输入问题（留空直接点发送默认「讲解这道题」）。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        HorizontalDivider()

                        // 底部模型选择栏 + 多轮追问输入框 + 发送/停止按钮
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 16.dp, top = 6.dp, bottom = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { showModelPickerSheet = !showModelPickerSheet },
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val iconBadge = when {
                                            selectedItem == null -> "⚙️"
                                            selectedItem.model.supportsVision -> "👁️"
                                            else -> "📄"
                                        }
                                        Text(text = iconBadge, fontSize = 13.sp)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = selectedItem?.let {
                                                "${it.model.displayName}（${it.provider.name}）"
                                            } ?: "未配置模型 · 点击查看",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            imageVector = Icons.Default.ArrowDropDown,
                                            contentDescription = "切换模型",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }

                                if (selectedItem?.provider?.apiProtocol == ApiProtocol.GEMINI_NATIVE) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Surface(
                                        modifier = Modifier.clickable {
                                            val nextMode = when (settings.geminiThinkingMode) {
                                                GeminiThinkingMode.FAST -> GeminiThinkingMode.BALANCED
                                                GeminiThinkingMode.BALANCED -> GeminiThinkingMode.DEEP
                                                GeminiThinkingMode.DEEP -> GeminiThinkingMode.FAST
                                                GeminiThinkingMode.AUTO -> GeminiThinkingMode.FAST
                                            }
                                            serviceScope.launch {
                                                container.settingsDataStore.setGeminiThinkingMode(nextMode)
                                            }
                                            Toast.makeText(
                                                serviceContext,
                                                "Gemini 速度档位：${nextMode.label}",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.8f),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    ) {
                                        Text(
                                            text = settings.geminiThinkingMode.shortLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.width(4.dp))
                                TextButton(
                                    onClick = {
                                        onMinimize()
                                        onOpenProviderSettings()
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("配置", fontSize = 12.sp)
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = draftQuestion,
                                    onValueChange = { draftQuestion = it },
                                    modifier = Modifier
                                        .weight(1f)
                                        .onFocusChanged { focusState ->
                                            if (focusState.isFocused) {
                                                requestSoftKeyboard()
                                            }
                                        },
                                    placeholder = {
                                        Text(
                                            if (hasTurns) "继续针对当前题目追问…"
                                            else "输入问题（留空点发送默认讲解）",
                                            fontSize = 12.5.sp
                                        )
                                    },
                                    maxLines = 3,
                                    textStyle = MaterialTheme.typography.bodyMedium,
                                    shape = RoundedCornerShape(12.dp)
                                )

                                if (isStreaming) {
                                    Button(
                                        onClick = { cancelStreamingAndKeepPartial() },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.error
                                        ),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Text("停止", fontSize = 13.sp)
                                    }
                                } else {
                                    Button(
                                        onClick = {
                                            val promptToSend = draftQuestion.trim().ifEmpty { DEFAULT_ASK_PROMPT }
                                            draftQuestion = ""
                                            submitFollowUpQuestion(promptToSend, selectedItem)
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Send,
                                            contentDescription = "发送",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 右下角缩放抓手
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(28.dp)
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                resizeWindowBy(dragAmount.x, dragAmount.y)
                            }
                        },
                    contentAlignment = Alignment.BottomEnd
                ) {
                    Text(
                        text = "◢",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.padding(end = 4.dp, bottom = 2.dp)
                    )
                }

                // 卡片内自研模型选择面板
                if (showModelPickerSheet) {
                    ModelPickerOverlay(
                        groups = enabledGroups,
                        selectedModelId = selectedItem?.model?.id,
                        onSelect = { chosen ->
                            selectedModelDbIdOverride = chosen.model.id
                            showModelPickerSheet = false
                            serviceScope.launch {
                                container.settingsDataStore.setLastSelectedModelDbId(chosen.model.id)
                            }
                        },
                        onGoConfig = {
                            showModelPickerSheet = false
                            onMinimize()
                            onOpenProviderSettings()
                        },
                        onDismiss = { showModelPickerSheet = false }
                    )
                }

                // 卡片内全幅放大核对层
                val zoomedBitmap = previewImageState
                if (showFullImagePreview && zoomedBitmap != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xEB101218))
                            .clickable { showFullImagePreview = false }
                            .padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = zoomedBitmap,
                            contentDescription = "放大查看裁剪题图",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit
                        )
                        Surface(
                            modifier = Modifier.align(Alignment.TopCenter),
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xAA000000)
                        ) {
                            Text(
                                text = "$imageDimensionLabel · 点击任意处返回",
                                color = Color.White,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * 平铺排开的历史记录面板：所有历史悬浮卡片以 2 列网格排开，随便点任意一张即可直接进去看原图与全部多轮内容
     */
    @Composable
    private fun HistoryGalleryPanel(
        sessions: List<ChatSessionEntity>,
        activeSessionId: Long?,
        onSelectSession: (ChatSessionEntity) -> Unit,
        onDeleteSession: (ChatSessionEntity) -> Unit,
        onNewCard: () -> Unit,
        modifier: Modifier = Modifier
    ) {
        if (sessions.isEmpty()) {
            Column(
                modifier = modifier.padding(20.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "还没有保存的历史记录",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "每次框选提问或追问后都会自动保存，之后点这里就能平铺看到所有卡片。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(14.dp))
                Button(onClick = onNewCard) {
                    Text("+ 新建悬浮卡片")
                }
            }
            return
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = modifier.padding(10.dp),
            contentPadding = PaddingValues(bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(sessions, key = { it.id }) { session ->
                val isCurrent = session.id == activeSessionId
                var thumbState by remember(session.imagePath) { mutableStateOf<ImageBitmap?>(null) }

                LaunchedEffect(session.imagePath) {
                    if (session.imagePath.isNotBlank()) {
                        thumbState = container.historyRepository
                            .loadThumbnail(session.imagePath, maxDimPx = 320)
                            ?.asImageBitmap()
                    } else {
                        thumbState = null
                    }
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectSession(session) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isCurrent) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    },
                    border = BorderStroke(
                        width = if (isCurrent) 1.5.dp else 1.dp,
                        color = if (isCurrent) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // 卡片顶图或纯文字标识 + 删除按钮
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(72.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF161A22)),
                            contentAlignment = Alignment.Center
                        ) {
                            val thumb = thumbState
                            if (thumb != null) {
                                Image(
                                    bitmap = thumb,
                                    contentDescription = "历史题图",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Text(
                                    text = if (session.imagePath.isNotBlank()) "题图加载中…" else "纯文字对话",
                                    color = Color(0xFFB5C0D4),
                                    fontSize = 11.sp
                                )
                            }

                            // 右上角删除小按钮
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(4.dp)
                                    .size(22.dp)
                                    .clickable { onDeleteSession(session) },
                                shape = CircleShape,
                                color = Color(0xAA000000)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "删除记录",
                                        tint = Color.White,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }

                            if (isCurrent) {
                                Surface(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(4.dp),
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.primary
                                ) {
                                    Text(
                                        text = "当前",
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        fontSize = 10.sp,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                    )
                                }
                            }
                        }

                        Text(
                            text = session.title.ifBlank { "题目对话" },
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )

                        if (session.previewSnippet.isNotBlank()) {
                            Text(
                                text = session.previewSnippet,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${session.turnCount} 轮",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = formatShortTime(session.updatedAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ErrorBannerCard(
        message: String,
        suggestConfig: Boolean,
        onRetry: () -> Unit,
        onGoConfig: () -> Unit
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "请求未成功",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onRetry) { Text("重试") }
                        if (suggestConfig) {
                            OutlinedButton(onClick = onGoConfig) { Text("去改配置") }
                        } else {
                            TextButton(onClick = onGoConfig) { Text("检查模型配置") }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ModelPickerOverlay(
        groups: List<ProviderWithModels>,
        selectedModelId: Long?,
        onSelect: (SelectableModelItem) -> Unit,
        onGoConfig: () -> Unit,
        onDismiss: () -> Unit
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x99000000))
                .clickable { onDismiss() }
                .padding(16.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .clickable(enabled = false) {},
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp,
                shadowElevation = 12.dp
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "选择解题模型",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        TextButton(onClick = onGoConfig) {
                            Text("管理供应商", fontSize = 12.sp)
                        }
                    }
                    HorizontalDivider()

                    if (groups.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("暂无已启用的模型", style = MaterialTheme.typography.bodyMedium)
                            Button(onClick = onGoConfig) { Text("去添加模型") }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = 6.dp)
                        ) {
                            groups.forEach { group ->
                                Text(
                                    text = "${group.provider.name} · ${group.provider.apiProtocol.label}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                                group.models.forEach { model ->
                                    val isSelected = model.id == selectedModelId
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onSelect(SelectableModelItem(group.provider, model)) }
                                            .background(
                                                if (isSelected) {
                                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                                } else {
                                                    Color.Transparent
                                                }
                                            )
                                            .padding(horizontal = 14.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = model.displayName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = model.modelId,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = if (model.supportsVision) "👁️ 视觉" else "📄 纯文本",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "已选中",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun formatShortTime(timestampMs: Long): String {
        val formatter = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        return formatter.format(Date(timestampMs))
    }

    companion object {
        private const val DEFAULT_ASK_PROMPT = "讲解这道题"
    }
}
