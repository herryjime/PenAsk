package com.screenask.overlay

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenask.data.SelectableModelItem
import com.screenask.data.db.ProviderWithModels

/** 卡片内错误提示与操作引导面板（支持纯文本拦图直达切换视觉模型） */
@Composable
internal fun ErrorBannerCard(
    message: String,
    suggestConfig: Boolean,
    suggestVisionSwitch: Boolean,
    onRetry: () -> Unit,
    onSwitchVisionModel: () -> Unit,
    onGoConfig: () -> Unit
) {
    Column(Modifier.fillMaxSize().padding(14.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Surface(Modifier.fillMaxWidth(), RoundedCornerShape(14.dp), MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (suggestVisionSwitch) "请切换支持看图的视觉模型" else "请求未成功",
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (suggestVisionSwitch) {
                        Button(onClick = onSwitchVisionModel) { Text("切换视觉模型") }
                        OutlinedButton(onClick = onGoConfig) { Text("管理模型") }
                    } else {
                        Button(onClick = onRetry) { Text("重试") }
                        if (suggestConfig) OutlinedButton(onClick = onGoConfig) { Text("去改配置") }
                        else TextButton(onClick = onGoConfig) { Text("检查模型配置") }
                    }
                }
            }
        }
    }
}

/** 卡片内自研分组模型选择浮层（避免悬浮窗内 DropdownMenu 触发 BadTokenException） */
@Composable
internal fun ModelPickerOverlay(
    groups: List<ProviderWithModels>,
    selectedModelId: Long?,
    hasQuestionImage: Boolean,
    onSelect: (SelectableModelItem) -> Unit,
    onGoConfig: () -> Unit,
    onDismiss: () -> Unit
) {
    Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable(onClick = onDismiss).padding(16.dp), Alignment.BottomCenter) {
        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).clickable(enabled = false) {},
            shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 8.dp, shadowElevation = 12.dp
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("选择解题模型", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        if (hasQuestionImage) {
                            Text("当前卡片含题目截图，请选择带 👁️ 标识的视觉模型", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    TextButton(onClick = onGoConfig) { Text("管理供应商", fontSize = 12.sp) }
                }
                HorizontalDivider()
                if (groups.isEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("暂无已启用的模型", style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = onGoConfig) { Text("去添加模型") }
                    }
                } else {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                        groups.forEach { group ->
                            Text(
                                "${group.provider.name} · ${group.provider.apiProtocol.label}",
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                            )
                            group.models.forEach { model ->
                                val isSelected = model.id == selectedModelId
                                Row(
                                    modifier = Modifier.fillMaxWidth()
                                        .clickable { onSelect(SelectableModelItem(group.provider, model)) }
                                        .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else Color.Transparent)
                                        .padding(horizontal = 14.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(model.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(model.modelId, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Text(
                                        text = if (model.supportsVision) "👁️ 视觉" else "📄 纯文本",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (hasQuestionImage && !model.supportsVision) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (isSelected) Icon(Icons.Default.Check, "已选中", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
