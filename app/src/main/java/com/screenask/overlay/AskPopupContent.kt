package com.screenask.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import com.screenask.ui.components.AnswerWebViewPool
import com.screenask.ui.components.ConversationTurnUi
import com.screenask.ui.components.MarkdownWebView

private val QUICK_PROMPTS = listOf(
    "讲解这道题",
    "只给思路，不直接给答案",
    "只给最终答案",
    "检查我的手写步骤哪里错了",
    "翻译并解释"
)

/**
 * 悬浮提问卡片主界面 Compose 根视图：
 * 历史记录墙覆盖展示时保持底层 MarkdownWebView 存活（仅切为 View.INVISIBLE），
 * 返回原卡片零闪烁、零重新解析，且完整保留公式阅读滚动位置。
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
    val providers by container.providerRepository.providersWithModelsFlow.collectAsState(emptyList())
    val settings by container.settingsDataStore.settingsFlow.collectAsState(AppSettings())
    val historySessions by container.historyRepository.allSessionsFlow.collectAsState(emptyList())

    val enabledGroups = remember(providers) {
        providers
            .filter { it.provider.enabled && it.provider.apiProtocol != ApiProtocol.ANTHROPIC_NATIVE }
            .mapNotNull { g ->
                g.sortedModels.filter { it.enabled }.takeIf { it.isNotEmpty() }?.let { g.copy(models = it) }
            }
    }
    val flatModels = remember(enabledGroups) {
        enabledGroups.flatMap { g -> g.models.map { SelectableModelItem(g.provider, it) } }
    }
    val effectiveModelId = controller.selectedModelDbIdOverride ?: settings.lastSelectedModelDbId
    val selectedItem = remember(flatModels, effectiveModelId) {
        flatModels.firstOrNull { it.model.id == effectiveModelId }
            ?: flatModels.firstOrNull { it.model.supportsVision }
            ?: flatModels.firstOrNull()
    }

    val turns = controller.turnsList.toList()
    val hasTurns = turns.isNotEmpty()
    val openSettings = {
        onMinimize()
        onOpenProviderSettings()
    }
    val webViewVisible = !controller.showHistoryGallery && !controller.showFullImagePreview

    Surface(
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        shadowElevation = 12.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                AskPopupHeaderBar(controller, windowHost, historySessions.size, turns.size, onMinimize)
                HorizontalDivider()

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Column(Modifier.fillMaxSize()) {
                        AskQuestionImageSection(
                            controller = controller,
                            hasTurns = hasTurns,
                            firstPrompt = turns.firstOrNull()?.userPrompt,
                            onRecapture = onRequestCaptureIntoCurrentCard
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            QUICK_PROMPTS.forEach { prompt ->
                                AssistChip(
                                    onClick = { controller.submitFollowUpQuestion(prompt, selectedItem) },
                                    label = { Text(prompt, fontSize = 12.sp) }
                                )
                            }
                        }

                        if (controller.previewImageState != null &&
                            selectedItem != null &&
                            !selectedItem.model.supportsVision &&
                            !container.ocrEngine.isAvailable &&
                            !controller.errorSuggestsVisionSwitch
                        ) {
                            InlineBanner(
                                text = "⚠️ 当前「${selectedItem.model.displayName}」为纯文本模型，无法识别题图 · 点击切换 👁️ 视觉模型",
                                bg = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                                fg = MaterialTheme.colorScheme.onErrorContainer,
                                onClick = { controller.showModelPickerSheet = true }
                            )
                        }
                        controller.visionNoticeBanner?.let { banner ->
                            InlineBanner(
                                text = banner,
                                bg = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                                fg = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }

                        AskMainBodyArea(
                            webViewPool = container.answerWebViewPool,
                            controller = controller,
                            selectedItem = selectedItem,
                            flatModelsEmpty = flatModels.isEmpty(),
                            turns = turns,
                            fontSizePx = settings.answerFontSizePx,
                            webViewVisible = webViewVisible,
                            onGoConfig = openSettings,
                            onCapture = onRequestCaptureIntoCurrentCard,
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                        HorizontalDivider()
                        AskPopupFooterInput(controller, windowHost, selectedItem, settings, hasTurns, openSettings)
                    }

                    if (controller.showHistoryGallery) {
                        val blockerInteraction = remember { MutableInteractionSource() }
                        Surface(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(interactionSource = blockerInteraction, indication = null) {},
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            HistoryGalleryPanel(
                                sessions = historySessions,
                                activeSessionId = controller.currentSessionId,
                                historyRepository = container.historyRepository,
                                pendingDeleteSession = controller.pendingDeleteSession,
                                onSelectSession = { controller.openSavedSessionById(it.id, true) },
                                onRequestDeleteSession = controller::requestDeleteSession,
                                onConfirmDeleteSession = controller::confirmDeleteSession,
                                onDismissDeleteConfirm = controller::dismissDeleteConfirm,
                                onNewCard = controller::createFreshBlankCard,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }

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

            if (controller.showModelPickerSheet) {
                ModelPickerOverlay(
                    groups = enabledGroups,
                    selectedModelId = selectedItem?.model?.id,
                    hasQuestionImage = controller.hasQuestionImage(),
                    onSelect = controller::selectModel,
                    onGoConfig = {
                        controller.showModelPickerSheet = false
                        openSettings()
                    },
                    onDismiss = { controller.showModelPickerSheet = false }
                )
            }

            val zoomed = controller.previewImageState
            if (controller.showFullImagePreview && zoomed != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xEB101218))
                        .clickable { controller.showFullImagePreview = false }
                        .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = zoomed,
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
private fun InlineBanner(text: String, bg: Color, fg: Color, onClick: (() -> Unit)? = null) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
        shape = RoundedCornerShape(8.dp),
        color = bg
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun AskPopupHeaderBar(
    controller: AskPopupController,
    host: AskPopupWindowHost,
    historyCount: Int,
    turnCount: Int,
    onMinimize: () -> Unit
) {
    val showHistory = controller.showHistoryGallery
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    host.dragWindowBy(dragAmount.x, dragAmount.y)
                }
            }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .width(24.dp)
                .height(4.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = if (showHistory) "历史记录（共 $historyCount 条）" else controller.activeModelTitle.ifBlank { "笔问 · 新悬浮卡片" },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${if (host.actualUsingA11yOverlay) "无障碍层" else "悬浮窗"} · ${if (turnCount > 0) "已 $turnCount 轮" else "当前卡片"} · ${if (host.isCardFocusedUiState) "聚焦态" else "笔记穿透态"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Surface(
            modifier = Modifier.clickable {
                controller.showModelPickerSheet = false
                controller.dismissDeleteConfirm()
                controller.showHistoryGallery = !showHistory
            },
            shape = RoundedCornerShape(10.dp),
            color = if (showHistory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.8f)
        ) {
            Text(
                text = if (showHistory) "返回" else "历史",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (showHistory) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
            )
        }
        Spacer(Modifier.width(6.dp))
        Surface(
            modifier = Modifier
                .size(30.dp)
                .clickable(onClick = controller::createFreshBlankCard),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Add, "新建悬浮卡片", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp))
            }
        }
        Spacer(Modifier.width(4.dp))
        TextButton(onMinimize, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
            Text("收起", fontSize = 12.sp)
        }
    }
}

@Composable
private fun AskQuestionImageSection(
    controller: AskPopupController,
    hasTurns: Boolean,
    firstPrompt: String?,
    onRecapture: () -> Unit
) {
    val previewImg = controller.previewImageState
    if (previewImg != null && !hasTurns) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .clickable { controller.showFullImagePreview = true },
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(Modifier.padding(8.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("当前题图（点击放大核对）", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(controller.imageDimensionLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("重截", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable(onClick = onRecapture))
                    }
                }
                Spacer(Modifier.height(6.dp))
                Image(
                    bitmap = previewImg,
                    contentDescription = "裁剪后的题目图片",
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(80.dp, 152.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF111318)),
                    contentScale = ContentScale.Fit
                )
            }
        }
    } else if (previewImg != null || hasTurns) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .let { if (previewImg != null) it.clickable { controller.showFullImagePreview = true } else it }
                .padding(horizontal = 12.dp, vertical = if (previewImg != null) 6.dp else 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (previewImg != null) {
                Image(
                    bitmap = previewImg,
                    contentDescription = "题图缩略图",
                    modifier = Modifier
                        .size(52.dp, 34.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF111318)),
                    contentScale = ContentScale.Crop
                )
                Column(Modifier.weight(1f)) {
                    Text(firstPrompt ?: "题目截图", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${controller.imageDimensionLabel} · 点击放大原题", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                TextButton(onRecapture, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                    Text("📷 补截题图", fontSize = 12.sp)
                }
                Spacer(Modifier.weight(1f))
            }
            if (controller.isStreaming) {
                if (previewImg != null) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                TextButton(
                    onClick = controller::cancelStreamingAndKeepPartial,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text("停止", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            } else {
                TextButton(controller::copyAllMarkdown, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                    Text(if (previewImg != null) "复制" else "复制全部", fontSize = 12.sp)
                }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun AskMainBodyArea(
    webViewPool: AnswerWebViewPool,
    controller: AskPopupController,
    selectedItem: SelectableModelItem?,
    flatModelsEmpty: Boolean,
    turns: List<ConversationTurnUi>,
    fontSizePx: Int,
    webViewVisible: Boolean,
    onGoConfig: () -> Unit,
    onCapture: () -> Unit,
    modifier: Modifier
) {
    val isWaitingFirst = controller.isStreaming &&
        turns.lastOrNull()?.let { it.answer.isEmpty() && it.reasoning.isEmpty() } == true
    val retry = { controller.submitFollowUpQuestion(controller.lastFailedPrompt, selectedItem) }

    Box(modifier) {
        when {
            flatModelsEmpty -> CenteredEmptyState(
                title = "还没有配置 AI 供应商与模型",
                body = "请先前往配置页面添加智谱 / 通义千问 / DeepSeek / Google Gemini 等模型。",
                actionLabel = "去配置模型与 API Key",
                onAction = onGoConfig
            )
            controller.errorMessage != null && turns.isEmpty() -> ErrorBannerCard(
                message = controller.errorMessage!!,
                suggestConfig = controller.errorSuggestsConfig,
                suggestVisionSwitch = controller.errorSuggestsVisionSwitch,
                onRetry = retry,
                onSwitchVisionModel = { controller.showModelPickerSheet = true },
                onGoConfig = onGoConfig
            )
            turns.isNotEmpty() -> Column(Modifier.fillMaxSize()) {
                MarkdownWebView(
                    webViewPool = webViewPool,
                    turns = turns,
                    isStreaming = controller.isStreaming,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    visible = webViewVisible,
                    fontSizePx = fontSizePx
                )
                if (isWaitingFirst) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                        Text(
                            text = "${controller.waitingStageLabel.ifBlank { "等待模型首字输出…" }}（${controller.waitingElapsedSec}s）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                controller.errorMessage?.let { midErr ->
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = midErr,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = if (controller.errorSuggestsVisionSwitch) {
                                    { controller.showModelPickerSheet = true }
                                } else {
                                    retry
                                }
                            ) {
                                Text(if (controller.errorSuggestsVisionSwitch) "换视觉模型" else "重试", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            controller.previewImageState == null -> CenteredEmptyState(
                title = "新悬浮卡片已就绪",
                body = "你可以直接框选屏幕上的新题目，或在下方输入文字提问；未点右上角「+」前会始终留在当前卡片。",
                actionLabel = "📷 框选屏幕题目",
                onAction = onCapture
            )
            else -> Box(Modifier.fillMaxSize().padding(14.dp), Alignment.Center) {
                Text(
                    text = "点击上方快捷提示词，或在下方输入问题（留空直接点发送默认「讲解这道题」）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CenteredEmptyState(title: String, body: String, actionLabel: String, onAction: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(18.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(14.dp))
        Button(onAction) { Text(actionLabel) }
    }
}

@Composable
private fun AskPopupFooterInput(
    controller: AskPopupController,
    host: AskPopupWindowHost,
    selectedItem: SelectableModelItem?,
    settings: AppSettings,
    hasTurns: Boolean,
    onGoConfig: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 10.dp, end = 16.dp, top = 6.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .clickable { controller.showModelPickerSheet = !controller.showModelPickerSheet },
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = when {
                            selectedItem == null -> "⚙️"
                            selectedItem.model.supportsVision -> "👁️"
                            else -> "📄"
                        },
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = selectedItem?.let { "${it.model.displayName}（${it.provider.name}）" } ?: "未配置模型 · 点击查看",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(Icons.Default.ArrowDropDown, "切换模型", Modifier.size(18.dp))
                }
            }
            if (selectedItem?.provider?.apiProtocol == ApiProtocol.GEMINI_NATIVE) {
                Spacer(Modifier.width(6.dp))
                Surface(
                    modifier = Modifier.clickable { controller.cycleGeminiThinkingMode(settings.geminiThinkingMode) },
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
            Spacer(Modifier.width(4.dp))
            TextButton(onGoConfig, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                Text("配置", fontSize = 12.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.Bottom) {
            OutlinedTextField(
                value = controller.draftQuestion,
                onValueChange = { controller.draftQuestion = it },
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { if (it.isFocused) host.requestSoftKeyboard() },
                placeholder = {
                    Text(if (hasTurns) "继续针对当前题目追问…" else "输入问题（留空点发送默认讲解）", fontSize = 12.5.sp)
                },
                maxLines = 3,
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(12.dp)
            )
            if (controller.isStreaming) {
                Button(
                    onClick = controller::cancelStreamingAndKeepPartial,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    contentPadding = PaddingValues(12.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("停止", fontSize = 13.sp)
                }
            } else {
                Button(
                    onClick = {
                        controller.submitFollowUpQuestion(
                            promptText = controller.draftQuestion.trim().ifEmpty { AskPopupController.DEFAULT_ASK_PROMPT },
                            selectedItem = selectedItem,
                            clearDraftIfAccepted = true
                        )
                    },
                    contentPadding = PaddingValues(12.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, "发送", Modifier.size(18.dp))
                }
            }
        }
    }
}
