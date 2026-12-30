package com.screenask.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.screenask.AppContainer
import com.screenask.capture.BitmapCropper
import com.screenask.capture.ImageCompressor
import com.screenask.data.SelectableModelItem
import com.screenask.data.db.ApiProtocol
import com.screenask.data.db.ChatSessionEntity
import com.screenask.data.db.ChatTurnEntity
import com.screenask.data.prefs.GeminiThinkingMode
import com.screenask.provider.ChatDelta
import com.screenask.provider.ChatRequest
import com.screenask.provider.LlmException
import com.screenask.provider.MultiTurnContextBuilder
import com.screenask.ui.components.ConversationTurnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 悬浮卡片核心业务状态与流式会话控制器：
 * - 管理当前卡片会话生命周期、题图 Bitmap 延迟安全回收与 Room 历史持久化；
 * - 统一执行纯文本模型带图拦截（VisionSendGuard）与长回答自适应渲染节流（StreamRenderThrottlePolicy）；
 * - 维护连点竞态防护（Job 归属校验）、首字前取消/失败空轮回退清理与历史删除二次确认状态。
 */
internal class AskPopupController(
    private val serviceContext: Context,
    private val container: AppContainer,
    private val serviceScope: CoroutineScope,
    private val postOnWindowIfAttached: (() -> Unit) -> Boolean,
    private val onClearFocusAndHideKeyboard: () -> Unit,
    private val onEnsureWindowAttached: () -> Unit,
    private val onDetachWindowOnly: () -> Unit
) {
    // 当前锁定悬浮卡片的会话与题图状态
    var currentSessionId: Long? = null
        private set
    private var pendingSessionCreateJob: Job? = null
    private var croppedBitmapRef: Bitmap? = null

    var previewImageState by mutableStateOf<ImageBitmap?>(null)
        private set
    var imageDimensionLabel by mutableStateOf("")
        private set
    var draftQuestion by mutableStateOf("")
    var showFullImagePreview by mutableStateOf(false)
    var showModelPickerSheet by mutableStateOf(false)
    var showHistoryGallery by mutableStateOf(false)
    var pendingDeleteSession by mutableStateOf<ChatSessionEntity?>(null)
        private set

    // 多轮对话与流式状态
    val turnsList = mutableStateListOf<ConversationTurnUi>()
    private var streamJob: Job? = null
    private var tickerJob: Job? = null
    private var activePendingTurnKey: String? = null

    var isStreaming by mutableStateOf(false)
        private set
    var waitingStageLabel by mutableStateOf("")
        private set
    var waitingElapsedSec by mutableStateOf(0)
        private set
    var errorMessage by mutableStateOf<String?>(null)
        private set
    var errorSuggestsConfig by mutableStateOf(false)
        private set
    var errorSuggestsVisionSwitch by mutableStateOf(false)
        private set
    var lastFailedPrompt by mutableStateOf("")
        private set
    var visionNoticeBanner by mutableStateOf<String?>(null)
        private set
    var activeModelTitle by mutableStateOf("")
        private set
    var selectedModelDbIdOverride by mutableStateOf<Long?>(null)
        private set

    fun hasActiveCard(isWindowAttached: Boolean): Boolean {
        return currentSessionId != null ||
            (croppedBitmapRef != null && croppedBitmapRef?.isRecycled == false) ||
            turnsList.isNotEmpty() ||
            isWindowAttached
    }

    fun hasQuestionImage(): Boolean {
        return croppedBitmapRef?.let { !it.isRecycled } == true
    }

    /**
     * 以新截取的题目图开启一张全新的悬浮卡片并立刻落库
     */
    fun openNewCardWithBitmap(croppedBitmap: Bitmap) {
        cancelStreamingAndKeepPartial()
        pendingSessionCreateJob?.cancel()
        onDetachWindowOnly()
        replaceActiveBitmapSafely(croppedBitmap)

        currentSessionId = null
        turnsList.clear()
        draftQuestion = ""
        lastFailedPrompt = ""
        showFullImagePreview = false
        showModelPickerSheet = false
        showHistoryGallery = false
        pendingDeleteSession = null
        waitingStageLabel = ""
        waitingElapsedSec = 0
        errorMessage = null
        errorSuggestsConfig = false
        errorSuggestsVisionSwitch = false
        visionNoticeBanner = null
        activeModelTitle = ""

        onEnsureWindowAttached()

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
        pendingDeleteSession = null
        errorMessage = null
        errorSuggestsVisionSwitch = false
        onEnsureWindowAttached()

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
        pendingDeleteSession = null
        waitingStageLabel = ""
        waitingElapsedSec = 0
        errorMessage = null
        errorSuggestsConfig = false
        errorSuggestsVisionSwitch = false
        visionNoticeBanner = null
        activeModelTitle = ""

        serviceScope.launch {
            container.settingsDataStore.setLastActiveSessionId(-1L)
        }

        onEnsureWindowAttached()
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
            errorSuggestsVisionSwitch = false
            visionNoticeBanner = null
            showFullImagePreview = false
            showModelPickerSheet = false
            showHistoryGallery = false
            pendingDeleteSession = null

            container.settingsDataStore.setLastActiveSessionId(full.session.id)
            if (showWindowIfHidden) {
                onEnsureWindowAttached()
            }
        }
    }

    fun syncPreviewBitmapIfAvailable() {
        croppedBitmapRef?.let { bmp ->
            if (!bmp.isRecycled) {
                previewImageState = bmp.asImageBitmap()
            }
        }
    }

    fun requestDeleteSession(session: ChatSessionEntity) {
        pendingDeleteSession = session
    }

    fun dismissDeleteConfirm() {
        pendingDeleteSession = null
    }

    fun confirmDeleteSession(session: ChatSessionEntity) {
        pendingDeleteSession = null
        serviceScope.launch {
            container.historyRepository.deleteSession(session)
            if (currentSessionId == session.id) {
                currentSessionId = null
                container.settingsDataStore.setLastActiveSessionId(-1L)
            }
            Toast.makeText(serviceContext, "已删除历史记录", Toast.LENGTH_SHORT).show()
        }
    }

    fun selectModel(chosen: SelectableModelItem) {
        selectedModelDbIdOverride = chosen.model.id
        showModelPickerSheet = false
        if (chosen.model.supportsVision && errorSuggestsVisionSwitch) {
            errorMessage = null
            errorSuggestsVisionSwitch = false
        }
        serviceScope.launch {
            container.settingsDataStore.setLastSelectedModelDbId(chosen.model.id)
        }
    }

    fun cycleGeminiThinkingMode(currentMode: GeminiThinkingMode) {
        val nextMode = when (currentMode) {
            GeminiThinkingMode.FAST -> GeminiThinkingMode.BALANCED
            GeminiThinkingMode.BALANCED -> GeminiThinkingMode.DEEP
            GeminiThinkingMode.DEEP -> GeminiThinkingMode.FAST
            GeminiThinkingMode.AUTO -> GeminiThinkingMode.FAST
        }
        serviceScope.launch {
            container.settingsDataStore.setGeminiThinkingMode(nextMode)
        }
        Toast.makeText(serviceContext, "Gemini 速度档位：${nextMode.label}", Toast.LENGTH_SHORT).show()
    }

    fun dismissTopOverlayOnBack(): Boolean {
        if (showFullImagePreview) {
            showFullImagePreview = false
            return true
        }
        if (showModelPickerSheet) {
            showModelPickerSheet = false
            return true
        }
        if (pendingDeleteSession != null) {
            pendingDeleteSession = null
            return true
        }
        if (showHistoryGallery) {
            showHistoryGallery = false
            return true
        }
        return false
    }

    fun cancelStreamingAndKeepPartial() {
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
     * 发送首轮提问或多轮追问：
     * - 若当前有题目截图但选中了纯文本模型且无可用 OCR，直接拦截并提示切换视觉模型（绝不丢掉题图照样发送）；
     * - 流式输出使用 StreamRenderThrottlePolicy 按回答长度自适应节流，首字 0ms 立即上屏，长公式回答不卡顿。
     */
    fun submitFollowUpQuestion(
        promptText: String,
        selectedItem: SelectableModelItem?,
        clearDraftIfAccepted: Boolean = false
    ) {
        val trimmedPrompt = promptText.trim().ifEmpty { DEFAULT_ASK_PROMPT }
        if (selectedItem == null) {
            errorMessage = "尚未配置可用模型，请先添加 Google Gemini 或 OpenAI 兼容供应商"
            errorSuggestsConfig = true
            errorSuggestsVisionSwitch = false
            return
        }

        val sourceBitmap = croppedBitmapRef?.takeIf { !it.isRecycled }
        // 若存在题图、模型不支持视觉且离线 OCR 不可用，立即在发起请求前拦截并提示换视觉模型
        if (sourceBitmap != null && !selectedItem.model.supportsVision && !container.ocrEngine.isAvailable) {
            val decision = VisionSendGuard.evaluate(
                hasQuestionImage = true,
                modelSupportsVision = false,
                modelDisplayName = selectedItem.model.displayName,
                ocrAvailable = false
            )
            if (decision is VisionSendDecision.BlockRequireVisionModel) {
                showHistoryGallery = false
                lastFailedPrompt = trimmedPrompt
                visionNoticeBanner = null
                errorMessage = decision.errorMessage
                errorSuggestsConfig = false
                errorSuggestsVisionSwitch = true
                return
            }
        }

        if (clearDraftIfAccepted) {
            draftQuestion = ""
        }

        cancelStreamingAndKeepPartial()
        showHistoryGallery = false
        pendingDeleteSession = null
        lastFailedPrompt = trimmedPrompt
        isStreaming = true
        waitingStageLabel = "正在准备多轮上下文…"
        waitingElapsedSec = 0
        errorMessage = null
        errorSuggestsConfig = false
        errorSuggestsVisionSwitch = false
        visionNoticeBanner = null

        val modelTitle = "${selectedItem.model.displayName} · ${selectedItem.provider.name}"
        activeModelTitle = modelTitle

        // 发送后自动收起软键盘，让出最大公式阅读视野
        onClearFocusAndHideKeyboard()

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
            val renderThrottler = StreamRenderThrottlePolicy()
            var scheduledRenderJob: Job? = null

            fun removeLocalEmptySlot() {
                if (activePendingTurnKey == localTurnKey) {
                    activePendingTurnKey = null
                }
                val idx = turnsList.indexOfFirst { it.key == localTurnKey }
                if (idx >= 0) {
                    turnsList.removeAt(idx)
                }
            }

            fun flushUiTurnSnapshotNow() {
                scheduledRenderJob?.cancel()
                scheduledRenderJob = null
                val idx = turnsList.indexOfFirst { it.key == localTurnKey }
                if (idx >= 0) {
                    turnsList[idx] = turnsList[idx].copy(
                        reasoning = reasoningSb.toString(),
                        answer = answerSb.toString()
                    )
                }
                renderThrottler.markEmitted(SystemClock.uptimeMillis())
            }

            fun scheduleThrottledUiFlush() {
                val totalChars = reasoningSb.length + answerSb.length
                val delayMs = renderThrottler.remainingDelayMs(SystemClock.uptimeMillis(), totalChars)
                if (delayMs == 0L) {
                    flushUiTurnSnapshotNow()
                } else if (scheduledRenderJob?.isActive != true) {
                    scheduledRenderJob = serviceScope.launch {
                        delay(delayMs)
                        if (streamJob === myStreamJob) {
                            flushUiTurnSnapshotNow()
                        }
                    }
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

                val currentBitmap = croppedBitmapRef?.takeIf { !it.isRecycled }
                var effectivePromptForModel = trimmedPrompt

                // 再次执行视觉拦截判定（兼容未来启用离线 OCR 但识别结果为空的场景，均不落库、不发空图请求）
                val ocrText = if (currentBitmap != null && !selectedItem.model.supportsVision && container.ocrEngine.isAvailable) {
                    waitingStageLabel = "正在识别题图文字（OCR）…"
                    container.ocrEngine.recognizeText(currentBitmap).getOrNull()
                } else {
                    null
                }
                val visionDecision = VisionSendGuard.evaluate(
                    hasQuestionImage = currentBitmap != null,
                    modelSupportsVision = selectedItem.model.supportsVision,
                    modelDisplayName = selectedItem.model.displayName,
                    ocrAvailable = container.ocrEngine.isAvailable,
                    ocrExtractedText = ocrText
                )

                val imagesToSend = when (visionDecision) {
                    is VisionSendDecision.BlockRequireVisionModel -> {
                        if (streamJob === myStreamJob) {
                            errorMessage = visionDecision.errorMessage
                            errorSuggestsConfig = false
                            errorSuggestsVisionSwitch = true
                        }
                        removeLocalEmptySlot()
                        return@launch
                    }

                    is VisionSendDecision.AllowWithOcrText -> {
                        visionNoticeBanner = visionDecision.noticeBanner
                        waitingStageLabel = "正在请求纯文本模型…"
                        effectivePromptForModel = "【题图 OCR 识别内容】\n${visionDecision.ocrText}\n\n$trimmedPrompt"
                        emptyList()
                    }

                    is VisionSendDecision.AllowWithImage -> {
                        val encoded = ImageCompressor.compressToJpegBase64(
                            source = currentBitmap!!,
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
                    }

                    is VisionSendDecision.AllowTextOnly -> {
                        val roundHint = if (newTurnIndex > 0) "第 ${newTurnIndex + 1} 轮追问 · " else ""
                        waitingStageLabel = "${roundHint}等待首字输出…"
                        emptyList()
                    }
                }

                // 通过视觉判定后再将本轮写入历史数据库，杜绝被拦截时留下脏记录
                val sessionId = currentSessionId ?: run {
                    val created = container.historyRepository.createSession(
                        title = trimmedPrompt.take(36),
                        imageBitmap = currentBitmap,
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

                val systemPrompt = selectedItem.model.systemPromptOverride
                    .takeIf { it.isNotBlank() }
                    ?: settings.defaultSystemPrompt

                val fullMessages = MultiTurnContextBuilder.buildMessages(
                    previousTurns = priorTurnsSnapshot,
                    newUserPrompt = effectivePromptForModel,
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
                    scheduleThrottledUiFlush()
                }

                // 流式正常结束：立刻冲刷最后一批节流缓冲字符，保证一字不漏
                scheduledRenderJob?.cancel()
                scheduledRenderJob = null
                if (answerSb.isEmpty() && reasoningSb.isEmpty()) {
                    if (streamJob === myStreamJob) {
                        errorMessage = "模型未返回任何内容，请检查模型 ID 或稍后重试"
                        errorSuggestsConfig = true
                        errorSuggestsVisionSwitch = false
                    }
                    removeLocalEmptySlot()
                    persistedTurn?.let { turnEntity ->
                        persistedTurn = null
                        container.historyRepository.deleteTurn(turnEntity)
                    }
                } else {
                    flushUiTurnSnapshotNow()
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
                scheduledRenderJob?.cancel()
                scheduledRenderJob = null
                if (answerSb.isNotEmpty() || reasoningSb.isNotEmpty()) {
                    flushUiTurnSnapshotNow()
                    savePartialPersistedTurnAsync()
                } else {
                    removeLocalEmptySlot()
                    deleteEmptyPersistedTurnAsync()
                }
            } catch (e: LlmException) {
                scheduledRenderJob?.cancel()
                scheduledRenderJob = null
                if (streamJob === myStreamJob) {
                    errorMessage = e.userMessage
                    errorSuggestsConfig = e.shouldPromptConfigEdit
                    errorSuggestsVisionSwitch = false
                }
                if (answerSb.isEmpty() && reasoningSb.isEmpty()) {
                    removeLocalEmptySlot()
                    deleteEmptyPersistedTurnAsync()
                } else {
                    flushUiTurnSnapshotNow()
                    savePartialPersistedTurnAsync()
                }
            } catch (e: Exception) {
                scheduledRenderJob?.cancel()
                scheduledRenderJob = null
                if (streamJob === myStreamJob) {
                    errorMessage = "请求异常：${e.localizedMessage ?: "未知错误"}"
                    errorSuggestsConfig = false
                    errorSuggestsVisionSwitch = false
                }
                if (answerSb.isEmpty() && reasoningSb.isEmpty()) {
                    removeLocalEmptySlot()
                    deleteEmptyPersistedTurnAsync()
                } else {
                    flushUiTurnSnapshotNow()
                    savePartialPersistedTurnAsync()
                }
            } finally {
                scheduledRenderJob?.cancel()
                scheduledRenderJob = null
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

    fun copyAllMarkdown() {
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

    fun destroyCompletely() {
        cancelStreamingAndKeepPartial()
        pendingSessionCreateJob?.cancel()
        pendingSessionCreateJob = null
        val old = croppedBitmapRef
        previewImageState = null
        croppedBitmapRef = null
        BitmapCropper.safeRecycle(old)
        turnsList.clear()
        currentSessionId = null
        pendingDeleteSession = null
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
            val posted = postOnWindowIfAttached { BitmapCropper.safeRecycle(oldBitmap) }
            if (!posted) {
                BitmapCropper.safeRecycle(oldBitmap)
            }
        }
    }

    companion object {
        const val DEFAULT_ASK_PROMPT = "讲解这道题"
    }
}
