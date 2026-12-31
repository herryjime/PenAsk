package com.screenask

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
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

/** 笔问主界面：平板横屏自动左侧 NavigationRail，竖屏/手机底部 NavigationBar */
class MainActivity : ComponentActivity() {
    private var requestedTabState by mutableStateOf(TAB_HOME)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestedTabState = intent?.getStringExtra(EXTRA_INITIAL_TAB) ?: TAB_HOME
        val container = (application as ScreenAskApp).container
        setContent {
            ScreenAskTheme {
                ScreenAskMainShell(container, requestedTabState) { requestedTabState = it }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_INITIAL_TAB)?.let { requestedTabState = it }
    }

    companion object {
        const val EXTRA_INITIAL_TAB = "extra_initial_tab"
        const val TAB_HOME = "home"
        const val TAB_PROVIDERS = "providers"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScreenAskMainShell(container: AppContainer, selectedTab: String, onSelectTab: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 700.dp
        val tabs = listOf(
            Triple(MainActivity.TAB_HOME, Icons.Default.Home, "首页" to "首页"),
            Triple(MainActivity.TAB_PROVIDERS, Icons.Default.Settings, "模型" to "模型与供应商")
        )
        Scaffold(
            topBar = {
                CenterAlignedTopAppBar(title = {
                    Text(if (selectedTab == MainActivity.TAB_PROVIDERS) "笔问 · 模型与供应商" else "笔问 · PenAsk", fontWeight = FontWeight.SemiBold)
                })
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        tabs.forEach { (id, icon, labels) ->
                            NavigationBarItem(selectedTab == id, { onSelectTab(id) }, { Icon(icon, labels.second) }, label = { Text(labels.second) })
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(Modifier.fillMaxSize().padding(innerPadding)) {
                if (useRail) {
                    NavigationRail(Modifier.fillMaxHeight()) {
                        Spacer(Modifier.height(12.dp))
                        tabs.forEach { (id, icon, labels) ->
                            NavigationRailItem(selectedTab == id, { onSelectTab(id) }, { Icon(icon, labels.first) }, label = { Text(labels.first) })
                        }
                    }
                }
                if (selectedTab == MainActivity.TAB_PROVIDERS) ProvidersScreen(container, Modifier.weight(1f))
                else HomeDashboardScreen(container, { onSelectTab(MainActivity.TAB_PROVIDERS) }, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun HomeDashboardScreen(container: AppContainer, onGoProviders: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val prefs = container.settingsDataStore

    val settings by prefs.settingsFlow.collectAsState(AppSettings())
    val status by container.serviceStatus.collectAsState()
    val providers by container.providerRepository.providersWithModelsFlow.collectAsState(emptyList())
    val enabledModelCount = remember(providers) { providers.filter { it.provider.enabled }.sumOf { g -> g.models.count { it.enabled } } }

    var hasOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var ignoringBattery by remember { mutableStateOf(checkIgnoringBatteryOptimizations(context)) }
    var promptDraft by remember { mutableStateOf(settings.defaultSystemPrompt) }
    var proxyDraft by remember { mutableStateOf(settings.httpProxy) }

    LaunchedEffect(settings.defaultSystemPrompt) { promptDraft = settings.defaultSystemPrompt }
    LaunchedEffect(settings.httpProxy) { proxyDraft = settings.httpProxy }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlay = Settings.canDrawOverlays(context)
                ignoringBattery = checkIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(Modifier.widthIn(max = 800.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // 1. 悬浮球总控与快捷状态卡片
            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f))) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("常驻悬浮球总开关", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                when {
                                    !status.accessibilityConnected -> "请先开启「无障碍服务」与「悬浮窗权限」"
                                    settings.floatingBallEnabled -> "无障碍服务已连接，悬浮球运行中"
                                    else -> "无障碍服务已连接，悬浮球已隐藏"
                                },
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(settings.floatingBallEnabled, { scope.launch { prefs.setFloatingBallEnabled(it) } })
                    }
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                        Button(
                            onClick = {
                                ScreenAskAccessibilityService.current()?.triggerCaptureFromUi()
                                    ?: Toast.makeText(context, "请先开启 笔问 无障碍服务", Toast.LENGTH_SHORT).show()
                            },
                            enabled = status.accessibilityConnected
                        ) { Text("立即截屏提问") }
                        OutlinedButton(onClick = onGoProviders) {
                            Text(if (enabledModelCount > 0) "已启用 $enabledModelCount 个模型" else "去配置 Gemini / OpenAI")
                        }
                        if (status.hasMinimizedSession) {
                            OutlinedButton(onClick = { ScreenAskAccessibilityService.current()?.restoreMinimizedSessionFromUi() }) {
                                Text("恢复上次卡片")
                            }
                        }
                    }
                    status.lastCaptureDebugInfo?.let {
                        Text("最近状态：$it", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            // 2. 权限与保活检查清单
            SettingCard("权限与平板保活检查", spacing = 12.dp) {
                PermissionCheckRow("1. 无障碍服务（必需）", "用于按需单帧截屏与全屏无偏移框选，待机零耗电。", status.accessibilityConnected, if (status.accessibilityConnected) "已开启" else "去开启") {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
                HorizontalDivider()
                PermissionCheckRow("2. 悬浮窗权限（强烈推荐）", "提问卡片默认使用 TYPE_APPLICATION_OVERLAY，避免 MagicOS 遮挡软键盘。", hasOverlay, if (hasOverlay) "已开启" else "去授权") {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                }
                HorizontalDivider()
                PermissionCheckRow("3. 忽略电池优化（推荐）", "防止平板锁屏后系统回收无障碍服务导致悬浮球消失。", ignoringBattery, if (ignoringBattery) "已开启" else "去设置") {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
                    }.onFailure {
                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }
            }

            // 3. 解题图像、网络与全局提示词设置
            SettingCard("解题图像、网络与提示词设置") {
                Text("上传题图长边上限：${settings.imageMaxEdgePx} px", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1024, 1536, 2048).forEach { px ->
                        FilterChip(settings.imageMaxEdgePx == px, { scope.launch { prefs.setImageMaxEdgePx(px) } }, { Text("${px}px") })
                    }
                }
                LabeledSlider({ "JPEG 压缩质量：${it.roundToInt()}%" }, settings.jpegQuality.toFloat(), 60f..95f) {
                    scope.launch { prefs.setJpegQuality(it.roundToInt()) }
                }
                LabeledSlider({ "请求超时：${it.roundToInt()} 秒" }, settings.requestTimeoutSec.toFloat(), 15f..120f) {
                    scope.launch { prefs.setRequestTimeoutSec(it.roundToInt()) }
                }
                Text("Gemini 思考速度档位：${settings.geminiThinkingMode.label}", style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GeminiThinkingMode.entries.forEach { mode ->
                        FilterChip(settings.geminiThinkingMode == mode, { scope.launch { prefs.setGeminiThinkingMode(mode) } }, { Text(mode.shortLabel) })
                    }
                }
                Text("可选 HTTP 代理（留空跟随系统 VPN）", style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    OutlinedTextField(proxyDraft, { proxyDraft = it }, Modifier.weight(1f), placeholder = { Text("例如 127.0.0.1:7890") }, singleLine = true)
                    Button(
                        onClick = {
                            scope.launch { prefs.setHttpProxy(proxyDraft) }
                            Toast.makeText(context, if (proxyDraft.isBlank()) "已清空 HTTP 代理，跟随系统网络" else "已保存代理：$proxyDraft", Toast.LENGTH_SHORT).show()
                        },
                        enabled = proxyDraft.trim() != settings.httpProxy
                    ) { Text("保存") }
                }
                LabeledSlider({ "解答正文字号：${it.roundToInt()} px" }, settings.answerFontSizePx.toFloat(), 13f..20f, steps = 6) {
                    scope.launch { prefs.setAnswerFontSizePx(it.roundToInt()) }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("全局默认 System Prompt", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    TextButton(onClick = {
                        promptDraft = AppSettings.DEFAULT_SYSTEM_PROMPT
                        scope.launch { prefs.setDefaultSystemPrompt(AppSettings.DEFAULT_SYSTEM_PROMPT) }
                        Toast.makeText(context, "已恢复默认学科老师提示词", Toast.LENGTH_SHORT).show()
                    }) { Text("恢复默认") }
                }
                OutlinedTextField(promptDraft, { promptDraft = it }, Modifier.fillMaxWidth(), minLines = 3, maxLines = 6, textStyle = MaterialTheme.typography.bodySmall)
                if (promptDraft.trim() != settings.defaultSystemPrompt.trim()) {
                    Button(onClick = {
                        scope.launch { prefs.setDefaultSystemPrompt(promptDraft) }
                        Toast.makeText(context, "全局提示词已保存", Toast.LENGTH_SHORT).show()
                    }) { Text("保存全局提示词") }
                }
            }

            // 4. 悬浮球与浮层偏好
            SettingCard("悬浮球与浮层偏好") {
                LabeledSlider({ "悬浮球直径：${it.roundToInt()} dp" }, settings.ballSizeDp.toFloat(), 36f..56f, steps = 19) {
                    scope.launch { prefs.setBallSizeDp(it.roundToInt()) }
                }
                LabeledSlider({ "悬浮球透明度：${(it * 100).roundToInt()}%" }, settings.ballAlpha, 0.30f..1.0f) {
                    scope.launch { prefs.setBallAlpha(it) }
                }
                ToggleSettingRow("闲置 3 秒自动贴边半隐藏", "已避开 MagicOS 侧滑返回手势，边缘轻松拖出", settings.autoSemiHide) {
                    scope.launch { prefs.setAutoSemiHide(it) }
                }
                ToggleSettingRow("框选松手直接弹出提问（极速模式）", "关闭时松手可微调四角；开启后松手立即弹出提问卡片", settings.instantPopupOnCropRelease) {
                    scope.launch { prefs.setInstantPopupOnCropRelease(it) }
                }
                ToggleSettingRow("提问卡片使用无障碍浮层（兼容开关）", "默认关闭（使用 TYPE_APPLICATION_OVERLAY 防遮挡输入法）", settings.useAccessibilityOverlayForPopup) {
                    scope.launch { prefs.setUseAccessibilityOverlayForPopup(it) }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SettingCard(title: String, spacing: androidx.compose.ui.unit.Dp = 10.dp, content: @Composable ColumnScope.() -> Unit) {
    Card(shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(spacing)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun LabeledSlider(
    label: (Float) -> String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onCommit: (Float) -> Unit
) {
    var draft by remember(value) { mutableFloatStateOf(value) }
    Text(label(draft), style = MaterialTheme.typography.bodyMedium)
    Slider(
        value = draft,
        onValueChange = { draft = it },
        onValueChangeFinished = { onCommit(draft) },
        valueRange = range,
        steps = steps
    )
}

@Composable
private fun PermissionCheckRow(title: String, description: String, granted: Boolean, actionLabel: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (granted) "✅ $title" else "⚠️ $title", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (granted) OutlinedButton(onClick = onClick) { Text(actionLabel) } else Button(onClick = onClick) { Text(actionLabel) }
    }
}

@Composable
private fun ToggleSettingRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onCheckedChange)
    }
}

private fun checkIgnoringBatteryOptimizations(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
