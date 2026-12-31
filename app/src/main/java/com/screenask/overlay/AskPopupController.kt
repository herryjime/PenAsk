package com.screenask.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.screenask.AppContainer
import com.screenask.capture.BitmapCropper
import com.screenask.capture.ImageCompressor
import com.screenask.data.SelectableModelItem
import com.screenask.data.db.*
import com.screenask.data.prefs.GeminiThinkingMode
import com.screenask.provider.*
import com.screenask.ui.components.ConversationTurnUi
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** 悬浮卡片核心状态与流式控制器：会话生命周期、Bitmap 回收、纯文本拦图、长回答节流与空轮清理 */
internal class AskPopupController(
    private val serviceContext: Context,
    private val container: AppContainer,
    private val serviceScope: CoroutineScope,
    private val postOnWindowIfAttached: (() -> Unit) -> Boolean,
    private val onClearFocusAndHideKeyboard: () -> Unit,
    private val onEnsureWindowAttached: () -> Unit,
    private val onDetachWindowOnly: () -> Unit
) {
    var currentSessionId: Long? = null; private set
    private var pendingSessionCreateJob: Job? = null
    private var croppedBitmapRef: Bitmap? = null

    var previewImageState by mutableStateOf<ImageBitmap?>(null); private set
    var imageDimensionLabel by mutableStateOf(""); private set
    var draftQuestion by mutableStateOf("")
    var showFullImagePreview by mutableStateOf(false)
    var showModelPickerSheet by mutableStateOf(false)
    var showHistoryGallery by mutableStateOf(false)
    var pendingDeleteSession by mutableStateOf<ChatSessionEntity?>(null); private set

    val turnsList = mutableStateListOf<ConversationTurnUi>()
    private var streamJob: Job? = null
    private var tickerJob: Job? = null
    private var activePendingTurnKey: String? = null

    var isStreaming by mutableStateOf(false); private set
    var waitingStageLabel by mutableStateOf(""); private set
    var waitingElapsedSec by mutableStateOf(0); private set
    var errorMessage by mutableStateOf<String?>(null); private set
    var errorSuggestsConfig by mutableStateOf(false); private set
    var errorSuggestsVisionSwitch by mutableStateOf(false); private set
    var lastFailedPrompt by mutableStateOf(""); private set
    var visionNoticeBanner by mutableStateOf<String?>(null); private set
    var activeModelTitle by mutableStateOf(""); private set
    var selectedModelDbIdOverride by mutableStateOf<Long?>(null); private set

    fun hasActiveCard(isWindowAttached: Boolean) = currentSessionId != null || hasQuestionImage() || turnsList.isNotEmpty() || isWindowAttached
    fun hasQuestionImage() = croppedBitmapRef?.isRecycled == false

    fun openNewCardWithBitmap(croppedBitmap: Bitmap) {
        cancelStreamingAndKeepPartial(); pendingSessionCreateJob?.cancel(); onDetachWindowOnly()
        replaceActiveBitmapSafely(croppedBitmap); resetCardUiState(clearSession = true); onEnsureWindowAttached()
        pendingSessionCreateJob = serviceScope.launch {
            setActiveSession(container.historyRepository.createSession("题目截屏", croppedBitmap).id)
        }
    }

    fun attachCapturedBitmapToCurrentCard(croppedBitmap: Bitmap) {
        replaceActiveBitmapSafely(croppedBitmap)
        showHistoryGallery = false; showFullImagePreview = false; pendingDeleteSession = null
        errorMessage = null; errorSuggestsVisionSwitch = false
        onEnsureWindowAttached()
        val prev = pendingSessionCreateJob
        pendingSessionCreateJob = serviceScope.launch {
            prev?.join()
            val id = currentSessionId
            if (id != null) {
                container.historyRepository.updateSessionImage(id, croppedBitmap); setActiveSession(id)
            } else {
                val created = container.historyRepository.createSession(turnsList.firstOrNull()?.userPrompt?.take(36) ?: "题目截屏", croppedBitmap, activeModelTitle)
                setActiveSession(created.id)
            }
        }
    }

    fun createFreshBlankCard() {
        cancelStreamingAndKeepPartial(); pendingSessionCreateJob?.cancel(); pendingSessionCreateJob = null
        replaceActiveBitmapSafely(null); resetCardUiState(clearSession = true)
        serviceScope.launch { container.settingsDataStore.setLastActiveSessionId(-1L) }
        onEnsureWindowAttached()
        Toast.makeText(serviceContext, "已创建新悬浮卡片（原记录已自动保存在「历史」中）", Toast.LENGTH_SHORT).show()
    }

    fun openSavedSessionById(sessionId: Long, showWindowIfHidden: Boolean = true) {
        cancelStreamingAndKeepPartial()
        serviceScope.launch {
            val full = container.historyRepository.getSessionWithTurns(sessionId) ?: run {
                if (showWindowIfHidden) Toast.makeText(serviceContext, "该历史记录不存在或已被删除", Toast.LENGTH_SHORT).show()
                return@launch
            }
            replaceActiveBitmapSafely(full.session.imagePath.takeIf { it.isNotBlank() }?.let { container.historyRepository.loadFullImage(it) })
            resetCardUiState(clearSession = false)
            activeModelTitle = full.session.lastModelName
            full.sortedTurns.mapTo(turnsList) { ConversationTurnUi("db_${it.id}", it.userPrompt, it.reasoningText, it.answerText, it.modelDisplayName) }
            setActiveSession(full.session.id)
            if (showWindowIfHidden) onEnsureWindowAttached()
        }
    }

    fun syncPreviewBitmapIfAvailable() { croppedBitmapRef?.takeIf { !it.isRecycled }?.let { previewImageState = it.asImageBitmap() } }
    fun requestDeleteSession(session: ChatSessionEntity) { pendingDeleteSession = session }
    fun dismissDeleteConfirm() { pendingDeleteSession = null }

    fun confirmDeleteSession(session: ChatSessionEntity) {
        pendingDeleteSession = null
        serviceScope.launch {
            container.historyRepository.deleteSession(session)
            if (currentSessionId == session.id) { currentSessionId = null; container.settingsDataStore.setLastActiveSessionId(-1L) }
            Toast.makeText(serviceContext, "已删除历史记录", Toast.LENGTH_SHORT).show()
        }
    }

    fun selectModel(chosen: SelectableModelItem) {
        selectedModelDbIdOverride = chosen.model.id; showModelPickerSheet = false
        if (chosen.model.supportsVision && errorSuggestsVisionSwitch) { errorMessage = null; errorSuggestsVisionSwitch = false }
        serviceScope.launch { container.settingsDataStore.setLastSelectedModelDbId(chosen.model.id) }
    }

    fun cycleGeminiThinkingMode(current: GeminiThinkingMode) {
        val next = when (current) {
            GeminiThinkingMode.FAST -> GeminiThinkingMode.BALANCED
            GeminiThinkingMode.BALANCED -> GeminiThinkingMode.DEEP
            else -> GeminiThinkingMode.FAST
        }
        serviceScope.launch { container.settingsDataStore.setGeminiThinkingMode(next) }
        Toast.makeText(serviceContext, "Gemini 速度档位：${next.label}", Toast.LENGTH_SHORT).show()
    }

    fun dismissTopOverlayOnBack(): Boolean = when {
        showFullImagePreview -> { showFullImagePreview = false; true }
        showModelPickerSheet -> { showModelPickerSheet = false; true }
        pendingDeleteSession != null -> { pendingDeleteSession = null; true }
        showHistoryGallery -> { showHistoryGallery = false; true }
        else -> false
    }

    fun cancelStreamingAndKeepPartial() {
        val pendingKey = activePendingTurnKey.also { activePendingTurnKey = null }
        if (pendingKey != null) {
            val idx = turnsList.indexOfFirst { it.key == pendingKey }
            if (idx >= 0 && turnsList[idx].answer.isBlank() && turnsList[idx].reasoning.isBlank()) turnsList.removeAt(idx)
        }
        streamJob?.cancel(); streamJob = null
        tickerJob?.cancel(); tickerJob = null
        isStreaming = false
    }

    fun submitFollowUpQuestion(promptText: String, selectedItem: SelectableModelItem?, clearDraftIfAccepted: Boolean = false) {
        val trimmedPrompt = promptText.trim().ifEmpty { DEFAULT_ASK_PROMPT }
        if (selectedItem == null) {
            errorMessage = "尚未配置可用模型，请先添加 Google Gemini 或 OpenAI 兼容供应商"
            errorSuggestsConfig = true; errorSuggestsVisionSwitch = false
            return
        }
        if (hasQuestionImage() && !selectedItem.model.supportsVision && !container.ocrEngine.isAvailable) {
            val blocked = VisionSendGuard.evaluate(true, false, selectedItem.model.displayName, false) as VisionSendDecision.BlockRequireVisionModel
            showHistoryGallery = false; lastFailedPrompt = trimmedPrompt; visionNoticeBanner = null
            errorMessage = blocked.errorMessage; errorSuggestsConfig = false; errorSuggestsVisionSwitch = true
            return
        }
        if (clearDraftIfAccepted) draftQuestion = ""

        cancelStreamingAndKeepPartial()
        showHistoryGallery = false; pendingDeleteSession = null
        lastFailedPrompt = trimmedPrompt; isStreaming = true
        waitingStageLabel = "正在准备多轮上下文…"; waitingElapsedSec = 0
        errorMessage = null; errorSuggestsConfig = false; errorSuggestsVisionSwitch = false; visionNoticeBanner = null
        activeModelTitle = "${selectedItem.model.displayName} · ${selectedItem.provider.name}"
        onClearFocusAndHideKeyboard()

        val priorTurns = turnsList.toList()
        val newTurnIndex = priorTurns.size
        val localTurnKey = "turn_${System.currentTimeMillis()}_$newTurnIndex"
        activePendingTurnKey = localTurnKey
        turnsList.add(ConversationTurnUi(localTurnKey, trimmedPrompt, modelName = selectedItem.model.displayName))

        val myTicker = serviceScope.launch { while (isStreaming) { delay(1000L); waitingElapsedSec += 1 } }.also { tickerJob = it }
        streamJob = serviceScope.launch {
            val myStream = coroutineContext[Job]
            var persistedTurn: ChatTurnEntity? = null
            val reasoningSb = StringBuilder()
            val answerSb = StringBuilder()
            val throttler = StreamRenderThrottlePolicy()
            var renderJob: Job? = null

            fun removeSlot() {
                if (activePendingTurnKey == localTurnKey) activePendingTurnKey = null
                turnsList.indexOfFirst { it.key == localTurnKey }.takeIf { it >= 0 }?.let(turnsList::removeAt)
            }
            fun flushUi() {
                renderJob?.cancel(); renderJob = null
                turnsList.indexOfFirst { it.key == localTurnKey }.takeIf { it >= 0 }?.let { idx ->
                    turnsList[idx] = turnsList[idx].copy(reasoning = reasoningSb.toString(), answer = answerSb.toString())
                }
                throttler.markEmitted(SystemClock.uptimeMillis())
            }
            fun scheduleFlush() {
                val wait = throttler.remainingDelayMs(SystemClock.uptimeMillis(), reasoningSb.length + answerSb.length)
                if (wait == 0L) flushUi()
                else if (renderJob?.isActive != true) {
                    renderJob = serviceScope.launch { delay(wait); if (streamJob === myStream) flushUi() }
                }
            }
            fun finalizePartialOrDelete() {
                val entity = persistedTurn ?: return
                if (answerSb.isEmpty() && reasoningSb.isEmpty()) {
                    persistedTurn = null; serviceScope.launch { container.historyRepository.deleteTurn(entity) }
                } else {
                    serviceScope.launch {
                        container.historyRepository.updateTurnResult(entity, reasoningSb.toString(), answerSb.toString(), selectedItem.model.displayName)
                    }
                }
            }
            fun handleError(msg: String, suggestConfig: Boolean, suggestVision: Boolean = false) {
                renderJob?.cancel(); renderJob = null
                if (streamJob === myStream) {
                    errorMessage = msg; errorSuggestsConfig = suggestConfig; errorSuggestsVisionSwitch = suggestVision
                }
                if (answerSb.isEmpty() && reasoningSb.isEmpty()) removeSlot() else flushUi()
                finalizePartialOrDelete()
            }

            try {
                pendingSessionCreateJob?.join()
                val settings = container.settingsDataStore.settingsFlow.first()
                container.settingsDataStore.setLastSelectedModelDbId(selectedItem.model.id)

                val bmp = croppedBitmapRef?.takeIf { !it.isRecycled }
                val ocrText = if (bmp != null && !selectedItem.model.supportsVision && container.ocrEngine.isAvailable) {
                    waitingStageLabel = "正在识别题图文字（OCR）…"
                    container.ocrEngine.recognizeText(bmp).getOrNull()
                } else null

                var effectivePrompt = trimmedPrompt
                val roundHint = if (newTurnIndex > 0) "第 ${newTurnIndex + 1} 轮追问 · " else ""
                val imagesToSend = when (val decision = VisionSendGuard.evaluate(bmp != null, selectedItem.model.supportsVision, selectedItem.model.displayName, container.ocrEngine.isAvailable, ocrText)) {
                    is VisionSendDecision.BlockRequireVisionModel -> { handleError(decision.errorMessage, suggestConfig = false, suggestVision = true); return@launch }
                    is VisionSendDecision.AllowWithOcrText -> {
                        visionNoticeBanner = decision.noticeBanner; waitingStageLabel = "正在请求纯文本模型…"
                        effectivePrompt = "【题图 OCR 识别内容】\n${decision.ocrText}\n\n$trimmedPrompt"; emptyList()
                    }
                    is VisionSendDecision.AllowWithImage -> {
                        val enc = ImageCompressor.compressToJpegBase64(bmp!!, settings.imageMaxEdgePx, settings.jpegQuality)
                        val modeHint = if (selectedItem.provider.apiProtocol == ApiProtocol.GEMINI_NATIVE) " · ${settings.geminiThinkingMode.shortLabel}" else ""
                        waitingStageLabel = "${roundHint}题图 ${(enc.sizeBytes / 1024).coerceAtLeast(1)}KB$modeHint · 等待首字…"
                        listOf(enc)
                    }
                    is VisionSendDecision.AllowTextOnly -> { waitingStageLabel = "${roundHint}等待首字输出…"; emptyList() }
                }

                val sessionId = currentSessionId ?: container.historyRepository.createSession(trimmedPrompt.take(36), bmp, activeModelTitle).id.also { setActiveSession(it) }
                persistedTurn = container.historyRepository.appendTurn(sessionId, newTurnIndex, trimmedPrompt, selectedItem.model.displayName)
                val req = ChatRequest(
                    selectedItem.model.modelId, selectedItem.model.systemPromptOverride.ifBlank { settings.defaultSystemPrompt },
                    MultiTurnContextBuilder.buildMessages(priorTurns, effectivePrompt, imagesToSend),
                    selectedItem.model.temperature, selectedItem.model.maxTokens, settings.geminiThinkingMode
                )

                container.providerRepository.streamChat(selectedItem.provider, selectedItem.model, req).collect { delta ->
                    if (tickerJob === myTicker) { myTicker.cancel(); tickerJob = null }
                    when (delta) {
                        is ChatDelta.Reasoning -> reasoningSb.append(delta.text)
                        is ChatDelta.Content -> answerSb.append(delta.text)
                    }
                    scheduleFlush()
                }
                renderJob?.cancel(); renderJob = null
                if (answerSb.isEmpty() && reasoningSb.isEmpty()) handleError("模型未返回任何内容，请检查模型 ID 或稍后重试", suggestConfig = true)
                else {
                    flushUi()
                    persistedTurn?.let { container.historyRepository.updateTurnResult(it, reasoningSb.toString(), answerSb.toString(), selectedItem.model.displayName) }
                }
            } catch (_: CancellationException) {
                renderJob?.cancel(); renderJob = null
                if (answerSb.isNotEmpty() || reasoningSb.isNotEmpty()) flushUi() else removeSlot()
                finalizePartialOrDelete()
            } catch (e: LlmException) {
                handleError(e.userMessage, e.shouldPromptConfigEdit)
            } catch (e: Exception) {
                handleError("请求异常：${e.localizedMessage ?: "未知错误"}", suggestConfig = false)
            } finally {
                renderJob?.cancel(); myTicker.cancel()
                if (activePendingTurnKey == localTurnKey) activePendingTurnKey = null
                if (streamJob === myStream) {
                    if (tickerJob === myTicker) tickerJob = null
                    isStreaming = false; streamJob = null
                }
            }
        }
    }

    fun copyAllMarkdown() {
        val text = turnsList.joinToString("\n\n---\n\n") { t -> (if (t.userPrompt.isNotBlank()) "**问：** ${t.userPrompt}\n\n" else "") + t.answer }.trim()
        if (text.isEmpty()) return
        (serviceContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("笔问 解答", text))
        Toast.makeText(serviceContext, "已复制全部多轮 Markdown 解答到剪贴板", Toast.LENGTH_SHORT).show()
    }

    fun destroyCompletely() {
        cancelStreamingAndKeepPartial(); pendingSessionCreateJob?.cancel(); pendingSessionCreateJob = null
        val old = croppedBitmapRef; previewImageState = null; croppedBitmapRef = null; BitmapCropper.safeRecycle(old)
        turnsList.clear(); currentSessionId = null; pendingDeleteSession = null
    }

    private suspend fun setActiveSession(id: Long) { currentSessionId = id; container.settingsDataStore.setLastActiveSessionId(id) }

    private fun resetCardUiState(clearSession: Boolean) {
        if (clearSession) currentSessionId = null
        turnsList.clear(); draftQuestion = ""; lastFailedPrompt = ""
        showFullImagePreview = false; showModelPickerSheet = false; showHistoryGallery = false; pendingDeleteSession = null
        waitingStageLabel = ""; waitingElapsedSec = 0
        errorMessage = null; errorSuggestsConfig = false; errorSuggestsVisionSwitch = false; visionNoticeBanner = null; activeModelTitle = ""
    }

    private fun replaceActiveBitmapSafely(newBitmap: Bitmap?) {
        val old = croppedBitmapRef; croppedBitmapRef = newBitmap
        if (newBitmap != null && !newBitmap.isRecycled) {
            previewImageState = newBitmap.asImageBitmap(); imageDimensionLabel = "${newBitmap.width} × ${newBitmap.height} px"
        } else {
            previewImageState = null; imageDimensionLabel = ""
        }
        if (old != null && old !== newBitmap && !old.isRecycled && !postOnWindowIfAttached { BitmapCropper.safeRecycle(old) }) {
            BitmapCropper.safeRecycle(old)
        }
    }

    companion object { const val DEFAULT_ASK_PROMPT = "讲解这道题" }
}
