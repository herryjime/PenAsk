package com.screenask

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.screenask.data.prefs.AppSettings
import com.screenask.data.prefs.GeminiThinkingMode
import com.screenask.service.ScreenAskAccessibilityService
import com.screenask.ui.providers.ProvidersScreen
import com.screenask.ui.theme.ScreenAskTheme
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * ScreenAsk 主界面（M1 + Gemini）：
 * - 平板横屏自动采用左侧 NavigationRail，竖屏/手机采用底部 NavigationBar；
 * - 首页：权限保活检查、悬浮球开关与外观、解题图像压缩/超时/全局 System Prompt 设置；
 * - 模型页：Google Gemini 原生 & OpenAI 兼容多供应商管理、拉取模型、实时测速与 Keystore 加密存储。
 */
class MainActivity : ComponentActivity() {

    private var requestedTabState by mutableStateOf(TAB_HOME)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestedTabState = intent?.getStringExtra(EXTRA_INITIAL_TAB) ?: TAB_HOME

        val container = (application as ScreenAskApp).container
        setContent {
            ScreenAskTheme {
                ScreenAskMainShell(
                    container = container,
                    selectedTab = requestedTabState,
                    onSelectTab = { requestedTabState = it }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_INITIAL_TAB)?.let { target ->
            requestedTabState = target
        }
    }

    companion object {
        const val EXTRA_INITIAL_TAB = "extra_initial_tab"
        const val TAB_HOME = "home"
        const val TAB_PROVIDERS = "providers"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScreenAskMainShell(
    container: AppContainer,
    selectedTab: String,
    onSelectTab: (String) -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 700.dp

        Scaffold(
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Text(
                            text = if (selectedTab == MainActivity.TAB_PROVIDERS) {
                                "笔问 · 模型与供应商"
                            } else {
                                "笔问 · PenAsk"
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        NavigationBarItem(
                            selected = selectedTab == MainActivity.TAB_HOME,
                            onClick = { onSelectTab(MainActivity.TAB_HOME) },
                            icon = { Icon(Icons.Default.Home, contentDescription = "首页") },
                            label = { Text("首页") }
                        )
                        NavigationBarItem(
                            selected = selectedTab == MainActivity.TAB_PROVIDERS,
                            onClick = { onSelectTab(MainActivity.TAB_PROVIDERS) },
                            icon = { Icon(Icons.Default.Settings, contentDescription = "模型配置") },
                            label = { Text("模型与供应商") }
                        )
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(modifier = Modifier.fillMaxHeight()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        NavigationRailItem(
                            selected = selectedTab == MainActivity.TAB_HOME,
                            onClick = { onSelectTab(MainActivity.TAB_HOME) },
                            icon = { Icon(Icons.Default.Home, contentDescription = "首页") },
                            label = { Text("首页") }
                        )
                        NavigationRailItem(
                            selected = selectedTab == MainActivity.TAB_PROVIDERS,
                            onClick = { onSelectTab(MainActivity.TAB_PROVIDERS) },
                            icon = { Icon(Icons.Default.Settings, contentDescription = "模型") },
                            label = { Text("模型") }
                        )
                    }
                }

                when (selectedTab) {
                    MainActivity.TAB_PROVIDERS -> ProvidersScreen(
                        container = container,
                        modifier = Modifier.weight(1f)
                    )

                    else -> HomeDashboardScreen(
                        container = container,
                        onGoProviders = { onSelectTab(MainActivity.TAB_PROVIDERS) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeDashboardScreen(
    container: AppContainer,
    onGoProviders: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val settings by container.settingsDataStore.settingsFlow.collectAsState(initial = AppSettings())
    val runtimeStatus by container.serviceStatus.collectAsState()
    val providersWithModels by container.providerRepository.providersWithModelsFlow
        .collectAsState(initial = emptyList())

    val enabledModelCount = remember(providersWithModels) {
        providersWithModels
            .filter { it.provider.enabled }
            .sumOf { group -> group.models.count { it.enabled } }
    }

    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var isIgnoringBattery by remember { mutableStateOf(checkIgnoringBatteryOptimizations(context)) }
    var promptDraft by remember { mutableStateOf(settings.defaultSystemPrompt) }
    var proxyDraft by remember { mutableStateOf(settings.httpProxy) }

    LaunchedEffect(settings.defaultSystemPrompt) {
        promptDraft = settings.defaultSystemPrompt
    }
    LaunchedEffect(settings.httpProxy) {
        proxyDraft = settings.httpProxy
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPermission = Settings.canDrawOverlays(context)
                isIgnoringBattery = checkIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier.widthIn(max = 800.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. 悬浮球总控与快捷状态卡片
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "常驻悬浮球总开关",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (runtimeStatus.accessibilityConnected) {
                                    if (settings.floatingBallEnabled) "无障碍服务已连接，悬浮球运行中"
                                    else "无障碍服务已连接，悬浮球已隐藏"
                                } else {
                                    "请先开启「无障碍服务」与「悬浮窗权限」"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.floatingBallEnabled,
                            onCheckedChange = { checked ->
                                scope.launch { container.settingsDataStore.setFloatingBallEnabled(checked) }
                            }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                val service = ScreenAskAccessibilityService.current()
                                if (service != null) {
                                    service.triggerCaptureFromUi()
                                } else {
                                    Toast.makeText(context, "请先开启 笔问 无障碍服务", Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = runtimeStatus.accessibilityConnected
                        ) {
                            Text("立即截屏提问")
                        }

                        OutlinedButton(onClick = onGoProviders) {
                            Text(
                                if (enabledModelCount > 0) "已启用 $enabledModelCount 个模型"
                                else "去配置 Gemini / OpenAI"
                            )
                        }

                        if (runtimeStatus.hasMinimizedSession) {
                            OutlinedButton(
                                onClick = {
                                    ScreenAskAccessibilityService.current()?.restoreMinimizedSessionFromUi()
                                }
                            ) {
                                Text("恢复上次卡片")
                            }
                        }
                    }

                    runtimeStatus.lastCaptureDebugInfo?.let { info ->
                        Text(
                            text = "最近状态：$info",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // 2. 权限与保活检查清单
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "权限与平板保活检查",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    PermissionCheckRow(
                        title = "1. 无障碍服务（必需）",
                        description = "用于按需单帧截屏与全屏无偏移框选，待机零耗电。",
                        granted = runtimeStatus.accessibilityConnected,
                        actionLabel = if (runtimeStatus.accessibilityConnected) "已开启" else "去开启",
                        onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    )

                    HorizontalDivider()

                    PermissionCheckRow(
                        title = "2. 悬浮窗权限（强烈推荐）",
                        description = "提问卡片默认使用 TYPE_APPLICATION_OVERLAY，避免 MagicOS 遮挡软键盘。",
                        granted = hasOverlayPermission,
                        actionLabel = if (hasOverlayPermission) "已开启" else "去授权",
                        onClick = {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                            )
                        }
                    )

                    HorizontalDivider()

                    PermissionCheckRow(
                        title = "3. 忽略电池优化（推荐）",
                        description = "防止平板锁屏后系统回收无障碍服务导致悬浮球消失。",
                        granted = isIgnoringBattery,
                        actionLabel = if (isIgnoringBattery) "已开启" else "去设置",
                        onClick = {
                            try {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            } catch (_: Exception) {
                                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            }
                        }
                    )
                }
            }

            // 3. 解题图像、网络与全局提示词设置（F7.1 / F8）
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "解题图像、网络与提示词设置",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    Text("上传题图长边上限：${settings.imageMaxEdgePx} px", style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1024, 1536, 2048).forEach { px ->
                            FilterChip(
                                selected = settings.imageMaxEdgePx == px,
                                onClick = {
                                    scope.launch { container.settingsDataStore.setImageMaxEdgePx(px) }
                                },
                                label = { Text("${px}px") }
                            )
                        }
                    }

                    Text("JPEG 压缩质量：${settings.jpegQuality}%", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = settings.jpegQuality.toFloat(),
                        onValueChange = { value ->
                            scope.launch { container.settingsDataStore.setJpegQuality(value.roundToInt()) }
                        },
                        valueRange = 60f..95f
                    )

                    Text("请求超时：${settings.requestTimeoutSec} 秒", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = settings.requestTimeoutSec.toFloat(),
                        onValueChange = { value ->
                            scope.launch { container.settingsDataStore.setRequestTimeoutSec(value.roundToInt()) }
                        },
                        valueRange = 15f..120f
                    )

                    Text(
                        text = "Gemini 思考速度档位：${settings.geminiThinkingMode.label}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GeminiThinkingMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.geminiThinkingMode == mode,
                                onClick = {
                                    scope.launch { container.settingsDataStore.setGeminiThinkingMode(mode) }
                                },
                                label = { Text(mode.shortLabel) }
                            )
                        }
                    }

                    Text("可选 HTTP 代理（留空跟随系统 VPN）", style = MaterialTheme.typography.bodyMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = proxyDraft,
                            onValueChange = { proxyDraft = it },
                            placeholder = { Text("例如 127.0.0.1:7890") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                scope.launch { container.settingsDataStore.setHttpProxy(proxyDraft) }
                                Toast.makeText(
                                    context,
                                    if (proxyDraft.isBlank()) "已清空 HTTP 代理，跟随系统网络" else "已保存代理：$proxyDraft",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            enabled = proxyDraft.trim() != settings.httpProxy
                        ) {
                            Text("保存")
                        }
                    }

                    Text("解答正文字号：${settings.answerFontSizePx} px", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = settings.answerFontSizePx.toFloat(),
                        onValueChange = { value ->
                            scope.launch { container.settingsDataStore.setAnswerFontSizePx(value.roundToInt()) }
                        },
                        valueRange = 13f..20f,
                        steps = 6
                    )

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "全局默认 System Prompt",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        TextButton(onClick = {
                            promptDraft = AppSettings.DEFAULT_SYSTEM_PROMPT
                            scope.launch {
                                container.settingsDataStore.setDefaultSystemPrompt(AppSettings.DEFAULT_SYSTEM_PROMPT)
                            }
                            Toast.makeText(context, "已恢复默认学科老师提示词", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("恢复默认")
                        }
                    }

                    OutlinedTextField(
                        value = promptDraft,
                        onValueChange = { promptDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                        maxLines = 6,
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                    if (promptDraft.trim() != settings.defaultSystemPrompt.trim()) {
                        Button(onClick = {
                            scope.launch { container.settingsDataStore.setDefaultSystemPrompt(promptDraft) }
                            Toast.makeText(context, "全局提示词已保存", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("保存全局提示词")
                        }
                    }
                }
            }

            // 4. 悬浮球与浮层参数设置
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "悬浮球与浮层偏好",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    Text("悬浮球直径：${settings.ballSizeDp} dp", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = settings.ballSizeDp.toFloat(),
                        onValueChange = { value ->
                            scope.launch { container.settingsDataStore.setBallSizeDp(value.roundToInt()) }
                        },
                        valueRange = 36f..56f,
                        steps = 19
                    )

                    Text("悬浮球透明度：${(settings.ballAlpha * 100).roundToInt()}%", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = settings.ballAlpha,
                        onValueChange = { value ->
                            scope.launch { container.settingsDataStore.setBallAlpha(value) }
                        },
                        valueRange = 0.30f..1.0f
                    )

                    ToggleSettingRow(
                        title = "闲置 3 秒自动贴边半隐藏",
                        subtitle = "已避开 MagicOS 侧滑返回手势，边缘轻松拖出",
                        checked = settings.autoSemiHide,
                        onCheckedChange = { enabled ->
                            scope.launch { container.settingsDataStore.setAutoSemiHide(enabled) }
                        }
                    )

                    ToggleSettingRow(
                        title = "框选松手直接弹出提问（极速模式）",
                        subtitle = "关闭时松手可微调四角；开启后松手立即弹出提问卡片",
                        checked = settings.instantPopupOnCropRelease,
                        onCheckedChange = { enabled ->
                            scope.launch { container.settingsDataStore.setInstantPopupOnCropRelease(enabled) }
                        }
                    )

                    ToggleSettingRow(
                        title = "提问卡片使用无障碍浮层（兼容开关）",
                        subtitle = "默认关闭（使用 TYPE_APPLICATION_OVERLAY 防遮挡输入法）",
                        checked = settings.useAccessibilityOverlayForPopup,
                        onCheckedChange = { enabled ->
                            scope.launch { container.settingsDataStore.setUseAccessibilityOverlayForPopup(enabled) }
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PermissionCheckRow(
    title: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (granted) "✅ $title" else "⚠️ $title",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (granted) {
            OutlinedButton(onClick = onClick) { Text(actionLabel) }
        } else {
            Button(onClick = onClick) { Text(actionLabel) }
        }
    }
}

@Composable
private fun ToggleSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun checkIgnoringBatteryOptimizations(context: android.content.Context): Boolean {
    val pm = context.getSystemService(PowerManager::class.java) ?: return false
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}
