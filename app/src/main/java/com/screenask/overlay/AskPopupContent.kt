package com.screenask.overlay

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenask.AppContainer
import com.screenask.data.SelectableModelItem
import com.screenask.data.db.ApiProtocol
import com.screenask.data.prefs.AppSettings
import com.screenask.ui.components.ConversationTurnUi
import com.screenask.ui.components.MarkdownWebView

/**
 * 悬浮提问卡片主界面 Compose 根视图：
 * 串联顶部拖拽栏、题图预览、快捷提示词、多轮离线公式 WebView、底部输入栏、历史墙及各类卡片内浮层。
 */
@Composable
internal fun AskPopupRootContent(
    container: AppContainer,
    controller: AskPopupController,
    windowHost: AskPopupWindowHost,
    onMinimize: () -> Unit,
    onRequestCaptureIntoCurrentCard: () -> Unit,
    onOpenProviderSettings: () -> Unit
) {
    windowHost.composeFocusManager = LocalFocusManager.current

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

    val effectiveModelId = controller.selectedModelDbIdOverride ?: settings.lastSelectedModelDbId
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

    val turnsSnapshot = controller.turnsList.toList()
    val hasTurns = turnsSnapshot.isNotEmpty()
    val latestTurn = turnsSnapshot.lastOrNull()
    val isWaitingFirstToken = controller.isStreaming &&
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
                AskPopupHeaderBar(
                    showHistoryGallery = controller.showHistoryGallery,
                    historyCount = historySessions.size,
                    activeModelTitle = controller.activeModelTitle,
                    actualUsingA11yOverlay = windowHost.actualUsingA11yOverlay,
                    turnCount = turnsSnapshot.size,
                    isCardFocused = windowHost.isCardFocusedUiState,
                    onDrag = { dx, dy -> windowHost.dragWindowBy(dx, dy) },
                    onToggleHistory = {
                        controller.showModelPickerSheet = false
                        controller.dismissDeleteConfirm()
                        controller.showHistoryGallery = !controller.showHistoryGallery
                    },
                    onCreateNewCard = { controller.createFreshBlankCard() },
                    onMinimize = onMinimize
                )

                HorizontalDivider()

                if (controller.showHistoryGallery) {
                    HistoryGalleryPanel(
                        sessions = historySessions,
                        activeSessionId = controller.currentSessionId,
                        historyRepository = container.historyRepository,
                        pendingDeleteSession = controller.pendingDeleteSession,
                        onSelectSession = { session ->
                            controller.openSavedSessionById(session.id, showWindowIfHidden = true)
                        },
                        onRequestDeleteSession = { session -> controller.requestDeleteSession(session) },
                        onConfirmDeleteSession = { session -> controller.confirmDeleteSession(session) },
                        onDismissDeleteConfirm = { controller.dismissDeleteConfirm() },
                        onNewCard = { controller.createFreshBlankCard() },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                } else {
                    AskQuestionImageSection(
                        previewImg = controller.previewImageState,
                        imageDimensionLabel = controller.imageDimensionLabel,
                        hasTurns = hasTurns,
                        firstPrompt = turnsSnapshot.firstOrNull()?.userPrompt,
                        isStreaming = controller.isStreaming,
                        onZoomImage = { controller.showFullImagePreview = true },
                        onRecapture = onRequestCaptureIntoCurrentCard,
                        onCopyMarkdown = { controller.copyAllMarkdown() },
                        onStopStreaming = { controller.cancelStreamingAndKeepPartial() }
                    )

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
                                onClick = { controller.submitFollowUpQuestion(prompt, selectedItem) },
                                label = { Text(prompt, fontSize = 12.sp) }
                            )
                        }
                    }

                    // 有题图但当前选中的是纯文本模型时的即时预警条（点一下直接切视觉模型）
                    val showVisionMismatchHint = controller.previewImageState != null &&
                        selectedItem != null &&
                        !selectedItem.model.supportsVision &&
                        !container.ocrEngine.isAvailable &&
                        !controller.errorSuggestsVisionSwitch
                    if (showVisionMismatchHint) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 2.dp)
                                .clickable { controller.showModelPickerSheet = true },
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f)
                        ) {
                            Text(
                                text = "⚠️ 当前「${selectedItem!!.model.displayName}」为纯文本模型，无法识别题图 · 点击切换 👁️ 视觉模型",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }

                    controller.visionNoticeBanner?.let { notice ->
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

                    AskMainBodyArea(
                        flatModelsEmpty = flatModels.isEmpty(),
                        turnsSnapshot = turnsSnapshot,
                        hasTurns = hasTurns,
                        previewImg = controller.previewImageState,
                        isStreaming = controller.isStreaming,
                        isWaitingFirstToken = isWaitingFirstToken,
                        waitingStageLabel = controller.waitingStageLabel,
                        waitingElapsedSec = controller.waitingElapsedSec,
                        errorMessage = controller.errorMessage,
                        errorSuggestsConfig = controller.errorSuggestsConfig,
                        errorSuggestsVisionSwitch = controller.errorSuggestsVisionSwitch,
                        answerFontSizePx = settings.answerFontSizePx,
                        onRetry = { controller.submitFollowUpQuestion(controller.lastFailedPrompt, selectedItem) },
                        onSwitchVisionModel = { controller.showModelPickerSheet = true },
                        onGoConfig = {
                            onMinimize()
                            onOpenProviderSettings()
                        },
                        onRequestCapture = onRequestCaptureIntoCurrentCard,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )

                    HorizontalDivider()

                    AskPopupFooterInput(
                        selectedItem = selectedItem,
                        settings = settings,
                        draftQuestion = controller.draftQuestion,
                        hasTurns = hasTurns,
                        isStreaming = controller.isStreaming,
                        onDraftChange = { controller.draftQuestion = it },
                        onInputFocused = { windowHost.requestSoftKeyboard() },
                        onToggleModelPicker = { controller.showModelPickerSheet = !controller.showModelPickerSheet },
                        onCycleGeminiThinkingMode = { controller.cycleGeminiThinkingMode(settings.geminiThinkingMode) },
                        onOpenProviderSettings = {
                            onMinimize()
                            onOpenProviderSettings()
                        },
                        onStop = { controller.cancelStreamingAndKeepPartial() },
                        onSend = {
                            val promptToSend = controller.draftQuestion.trim()
                                .ifEmpty { AskPopupController.DEFAULT_ASK_PROMPT }
                            controller.submitFollowUpQuestion(
                                promptText = promptToSend,
                                selectedItem = selectedItem,
                                clearDraftIfAccepted = true
                            )
                        }
                    )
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
                            windowHost.resizeWindowBy(dragAmount.x, dragAmount.y)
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

            // 卡片内模型选择面板
            if (controller.showModelPickerSheet) {
                ModelPickerOverlay(
                    groups = enabledGroups,
                    selectedModelId = selectedItem?.model?.id,
                    hasQuestionImage = controller.hasQuestionImage(),
                    onSelect = { chosen -> controller.selectModel(chosen) },
                    onGoConfig = {
                        controller.showModelPickerSheet = false
                        onMinimize()
                        onOpenProviderSettings()
                    },
                    onDismiss = { controller.showModelPickerSheet = false }
                )
            }

            // 卡片内全幅放大核对层
            val zoomedBitmap = controller.previewImageState
            if (controller.showFullImagePreview && zoomedBitmap != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xEB101218))
                        .clickable { controller.showFullImagePreview = false }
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
                            text = "${controller.imageDimensionLabel} · 点击任意处返回",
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

@Composable
private fun AskPopupHeaderBar(
    showHistoryGallery: Boolean,
    historyCount: Int,
    activeModelTitle: String,
    actualUsingA11yOverlay: Boolean,
    turnCount: Int,
    isCardFocused: Boolean,
    onDrag: (Float, Float) -> Unit,
    onToggleHistory: () -> Unit,
    onCreateNewCard: () -> Unit,
    onMinimize: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount.x, dragAmount.y)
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
                    "历史记录（共 $historyCount 条）"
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
                    append(if (turnCount > 0) "已 $turnCount 轮" else "当前卡片")
                    append(" · ")
                    append(if (isCardFocused) "聚焦态" else "笔记穿透态")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Surface(
            modifier = Modifier.clickable { onToggleHistory() },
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
                .clickable { onCreateNewCard() },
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

        TextButton(
            onClick = onMinimize,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text("收起", fontSize = 12.sp)
        }
    }
}

@Composable
private fun AskQuestionImageSection(
    previewImg: ImageBitmap?,
    imageDimensionLabel: String,
    hasTurns: Boolean,
    firstPrompt: String?,
    isStreaming: Boolean,
    onZoomImage: () -> Unit,
    onRecapture: () -> Unit,
    onCopyMarkdown: () -> Unit,
    onStopStreaming: () -> Unit
) {
    if (previewImg != null) {
        if (!hasTurns) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .clickable { onZoomImage() },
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
                                modifier = Modifier.clickable { onRecapture() }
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
                    .clickable { onZoomImage() }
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
                        text = firstPrompt ?: "题目截图",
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
                        onClick = onCopyMarkdown,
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
                        onClick = onStopStreaming,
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(
                onClick = onRecapture,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text("📷 补截题图", fontSize = 12.sp)
            }
            if (isStreaming) {
                TextButton(
                    onClick = onStopStreaming,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text("停止", fontSize = 12.sp)
                }
            } else {
                TextButton(
                    onClick = onCopyMarkdown,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text("复制全部", fontSize = 12.sp)
                }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun AskMainBodyArea(
    flatModelsEmpty: Boolean,
    turnsSnapshot: List<ConversationTurnUi>,
    hasTurns: Boolean,
    previewImg: ImageBitmap?,
    isStreaming: Boolean,
    isWaitingFirstToken: Boolean,
    waitingStageLabel: String,
    waitingElapsedSec: Int,
    errorMessage: String?,
    errorSuggestsConfig: Boolean,
    errorSuggestsVisionSwitch: Boolean,
    answerFontSizePx: Int,
    onRetry: () -> Unit,
    onSwitchVisionModel: () -> Unit,
    onGoConfig: () -> Unit,
    onRequestCapture: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier) {
        when {
            flatModelsEmpty -> {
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
                    Button(onClick = onGoConfig) {
                        Text("去配置模型与 API Key")
                    }
                }
            }

            errorMessage != null && turnsSnapshot.isEmpty() -> {
                ErrorBannerCard(
                    message = errorMessage,
                    suggestConfig = errorSuggestsConfig,
                    suggestVisionSwitch = errorSuggestsVisionSwitch,
                    onRetry = onRetry,
                    onSwitchVisionModel = onSwitchVisionModel,
                    onGoConfig = onGoConfig
                )
            }

            hasTurns -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    MarkdownWebView(
                        turns = turnsSnapshot,
                        isStreaming = isStreaming,
                        fontSizePx = answerFontSizePx,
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
                                if (errorSuggestsVisionSwitch) {
                                    TextButton(onClick = onSwitchVisionModel) {
                                        Text("换视觉模型", fontSize = 12.sp)
                                    }
                                } else {
                                    TextButton(onClick = onRetry) {
                                        Text("重试", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            previewImg == null -> {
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
                    Button(onClick = onRequestCapture) {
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
}

@Composable
private fun AskPopupFooterInput(
    selectedItem: SelectableModelItem?,
    settings: AppSettings,
    draftQuestion: String,
    hasTurns: Boolean,
    isStreaming: Boolean,
    onDraftChange: (String) -> Unit,
    onInputFocused: () -> Unit,
    onToggleModelPicker: () -> Unit,
    onCycleGeminiThinkingMode: () -> Unit,
    onOpenProviderSettings: () -> Unit,
    onStop: () -> Unit,
    onSend: () -> Unit
) {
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
                    .clickable { onToggleModelPicker() },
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
                    modifier = Modifier.clickable { onCycleGeminiThinkingMode() },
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
                onClick = onOpenProviderSettings,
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
                onValueChange = onDraftChange,
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { focusState ->
                        if (focusState.isFocused) {
                            onInputFocused()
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
                    onClick = onStop,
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
                    onClick = onSend,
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
