package com.screenask.ui.providers

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenask.AppContainer
import com.screenask.data.db.*
import com.screenask.provider.*
import kotlinx.coroutines.launch

/** 多模型供应商与模型管理页（支持 Google Gemini 原生 + OpenAI 兼容协议、拉取模型、实时测速与加密存储） */
@Composable
fun ProvidersScreen(container: AppContainer, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = container.providerRepository
    val providersWithModels by repo.providersWithModelsFlow.collectAsState(emptyList())

    var showEditor by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<ProviderEntity?>(null) }
    var initialPreset by remember { mutableStateOf<ProviderPreset?>(null) }
    var editingModelTarget by remember { mutableStateOf<Pair<Long, ModelEntity?>?>(null) }
    var deletingProvider by remember { mutableStateOf<ProviderEntity?>(null) }
    var fetchingProviderId by remember { mutableStateOf<Long?>(null) }
    var fetchedModelsDialog by remember { mutableStateOf<Pair<ProviderEntity, List<RemoteModel>>?>(null) }
    val testingModels = remember { mutableStateMapOf<Long, Boolean>() }
    val testLabels = remember { mutableStateMapOf<Long, String>() }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 820.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(0.42f))) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("模型供应商与 API 管理", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("所有 API Key 均通过 Android Keystore（AES-256-GCM）本地加密保存，不上传第三方服务器。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button({ editingProvider = null; initialPreset = PresetProviders.all.first(); showEditor = true }) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Text(" 添加模型供应商")
                    }
                }
            }

            if (providersWithModels.isEmpty()) {
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(0.45f), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("尚未添加任何模型供应商", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text("点击上方按钮一键选用 Google Gemini 原生模板，或通义千问 / DeepSeek / OpenAI / 硅基流动 / OpenRouter / 局域网 Ollama 模板，填入 API Key 即可在悬浮窗里直接圈题解题。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                providersWithModels.forEach { group ->
                    val provider = group.provider
                    val isFetching = fetchingProviderId == provider.id
                    Card(Modifier.fillMaxWidth(), RoundedCornerShape(16.dp)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(provider.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                        Surface(shape = RoundedCornerShape(6.dp), color = if (provider.apiProtocol == ApiProtocol.GEMINI_NATIVE) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer) {
                                            Text(provider.apiProtocol.label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                        }
                                    }
                                    Text(provider.baseUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val maskedKey = remember(provider.encryptedApiKey) { repo.maskStoredKey(provider.encryptedApiKey) }
                                    Text("API Key：$maskedKey", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(provider.enabled, { scope.launch { repo.toggleProviderEnabled(provider, it) } })
                            }
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                                OutlinedButton(enabled = !isFetching, onClick = {
                                    fetchingProviderId = provider.id
                                    scope.launch {
                                        try {
                                            val remote = repo.fetchRemoteModels(provider)
                                            if (remote.isEmpty()) Toast.makeText(context, "远端未返回可用模型列表，可手动添加模型 ID", Toast.LENGTH_LONG).show()
                                            else fetchedModelsDialog = provider to remote
                                        } catch (e: LlmException) { Toast.makeText(context, e.userMessage, Toast.LENGTH_LONG).show() }
                                        catch (e: Exception) { Toast.makeText(context, "拉取模型失败：${e.localizedMessage}", Toast.LENGTH_LONG).show() }
                                        finally { fetchingProviderId = null }
                                    }
                                }) {
                                    if (isFetching) { CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp); Text(" 拉取中…", fontSize = 12.sp) }
                                    else Text("一键拉取模型", fontSize = 12.sp)
                                }
                                OutlinedButton({ editingModelTarget = provider.id to null }) { Text("+ 添加模型", fontSize = 12.sp) }
                                TextButton({ editingProvider = provider; initialPreset = null; showEditor = true }) { Text("编辑", fontSize = 12.sp) }
                                TextButton({ deletingProvider = provider }) { Text("删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
                            }
                            val models = group.sortedModels
                            if (models.isEmpty()) {
                                Text("暂无模型，可点击「一键拉取模型」或「+ 添加模型」。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                HorizontalDivider()
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    models.forEach { model ->
                                        val testing = testingModels[model.id] == true
                                        val label = testLabels[model.id]
                                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text("${if (model.supportsVision) "👁️" else "📄"} ${model.displayName}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(if (label.isNullOrBlank()) model.modelId else "${model.modelId}  ·  $label", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            TextButton(enabled = !testing, onClick = {
                                                testingModels[model.id] = true; testLabels[model.id] = "测试中…"
                                                scope.launch {
                                                    try { testLabels[model.id] = "✅ ${repo.testModelConnection(provider, model.modelId)}ms" }
                                                    catch (e: LlmException) { testLabels[model.id] = "❌ 失败"; Toast.makeText(context, e.userMessage, Toast.LENGTH_LONG).show() }
                                                    catch (e: Exception) { testLabels[model.id] = "❌ 异常"; Toast.makeText(context, "测速异常：${e.localizedMessage}", Toast.LENGTH_LONG).show() }
                                                    finally { testingModels[model.id] = false }
                                                }
                                            }) { Text(if (testing) "…" else "测速", fontSize = 12.sp) }
                                            IconButton({ editingModelTarget = provider.id to model }, Modifier.size(30.dp)) { Icon(Icons.Default.Edit, "编辑模型", Modifier.size(16.dp)) }
                                            IconButton({ scope.launch { repo.deleteModel(model) } }, Modifier.size(30.dp)) { Icon(Icons.Default.Delete, "删除模型", Modifier.size(16.dp)) }
                                            Switch(model.enabled, { scope.launch { repo.saveModel(model.copy(enabled = it)) } })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showEditor) {
        ProviderEditorDialog(editingProvider, initialPreset, editingProvider?.let { repo.maskStoredKey(it.encryptedApiKey) }, { showEditor = false }) { name, proto, url, key, headers, models ->
            showEditor = false
            scope.launch {
                val ex = editingProvider
                if (ex == null) repo.createProvider(name, proto, url, key.orEmpty(), headers, models)
                else repo.updateProvider(ex, name, proto, url, key, headers, ex.enabled)
            }
        }
    }
    editingModelTarget?.let { (pid, ex) ->
        ModelEditorDialog(pid, ex, { editingModelTarget = null }) { updated -> editingModelTarget = null; scope.launch { repo.saveModel(updated) } }
    }
    fetchedModelsDialog?.let { (provider, remote) ->
        RemoteModelsPickerDialog(provider.name, remote, { fetchedModelsDialog = null }) { chosen ->
            fetchedModelsDialog = null
            scope.launch { repo.addRemoteModelsToProvider(provider.id, chosen); Toast.makeText(context, "已加入 ${chosen.size} 个模型", Toast.LENGTH_SHORT).show() }
        }
    }
    deletingProvider?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingProvider = null }, title = { Text("删除供应商") },
            text = { Text("确定要删除「${target.name}」及其下属全部模型配置吗？") },
            confirmButton = { Button({ deletingProvider = null; scope.launch { repo.deleteProvider(target) } }) { Text("确认删除") } },
            dismissButton = { TextButton({ deletingProvider = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun ProviderEditorDialog(
    existing: ProviderEntity?, initialPreset: ProviderPreset?, existingMaskedKey: String?,
    onDismiss: () -> Unit, onSave: (String, ApiProtocol, String, String?, String, List<PresetModelSpec>) -> Unit
) {
    var name by remember { mutableStateOf(existing?.name ?: initialPreset?.name.orEmpty()) }
    var protocol by remember { mutableStateOf(existing?.apiProtocol ?: initialPreset?.protocol ?: ApiProtocol.GEMINI_NATIVE) }
    var baseUrl by remember { mutableStateOf(existing?.baseUrl ?: initialPreset?.baseUrl.orEmpty()) }
    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var customHeaders by remember { mutableStateOf(existing?.customHeadersJson.orEmpty()) }
    var presetModels by remember { mutableStateOf(if (existing == null) initialPreset?.suggestedModels.orEmpty() else emptyList()) }
    var presetHint by remember { mutableStateOf(initialPreset?.hint.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(if (existing == null) "添加模型供应商" else "编辑供应商") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (existing == null) {
                    Text("一键套用预置模板：", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PresetProviders.all.forEach { p ->
                            AssistChip({ name = p.name; protocol = p.protocol; baseUrl = p.baseUrl; presetModels = p.suggestedModels; presetHint = p.hint }, { Text(p.name, fontSize = 12.sp) })
                        }
                    }
                    if (presetHint.isNotBlank()) Text(presetHint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(protocol == ApiProtocol.GEMINI_NATIVE, { protocol = ApiProtocol.GEMINI_NATIVE; if (baseUrl.isBlank()) baseUrl = GeminiProvider.DEFAULT_BASE_URL }, { Text("Google Gemini 原生") })
                    FilterChip(protocol == ApiProtocol.OPENAI_COMPATIBLE, { protocol = ApiProtocol.OPENAI_COMPATIBLE }, { Text("OpenAI 兼容") })
                }
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("供应商名称") }, singleLine = true)
                OutlinedTextField(baseUrl, { baseUrl = it }, Modifier.fillMaxWidth(), label = { Text("Base URL") }, singleLine = true, placeholder = { Text(if (protocol == ApiProtocol.GEMINI_NATIVE) GeminiProvider.DEFAULT_BASE_URL else "https://api.openai.com/v1") })
                OutlinedTextField(
                    apiKey, { apiKey = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(if (existing == null) "API Key（本地加密存储）" else "新 API Key（留空保持原密钥不变）") },
                    placeholder = { Text(existingMaskedKey ?: "粘贴 API Key（局域网 Ollama 可留空）") },
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { TextButton({ showKey = !showKey }) { Text(if (showKey) "隐藏" else "显示", fontSize = 11.sp) } }
                )
                OutlinedTextField(customHeaders, { customHeaders = it }, Modifier.fillMaxWidth(), label = { Text("自定义请求头 JSON（可选）") }, placeholder = { Text("{\"HTTP-Referer\":\"https://example.com\"}") }, maxLines = 3)
                if (existing == null && presetModels.isNotEmpty()) {
                    Text("保存后将自动预填 ${presetModels.size} 个常用模型（也可稍后一键拉取最新列表）。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        },
        confirmButton = {
            Button(enabled = baseUrl.isNotBlank(), onClick = {
                onSave(name.trim().ifBlank { protocol.label }, protocol, baseUrl.trim(), if (existing == null) apiKey else apiKey.takeIf { it.isNotBlank() }, customHeaders.trim(), presetModels)
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } }
    )
}

@Composable
private fun ModelEditorDialog(providerId: Long, existing: ModelEntity?, onDismiss: () -> Unit, onSave: (ModelEntity) -> Unit) {
    var displayName by remember { mutableStateOf(existing?.displayName.orEmpty()) }
    var editedNameManually by remember { mutableStateOf(existing != null) }
    var modelId by remember { mutableStateOf(existing?.modelId.orEmpty()) }
    var supportsVision by remember { mutableStateOf(existing?.supportsVision ?: true) }
    var tempStr by remember { mutableStateOf(existing?.temperature?.toString().orEmpty()) }
    var maxTokensStr by remember { mutableStateOf(existing?.maxTokens?.toString().orEmpty()) }
    var systemPrompt by remember { mutableStateOf(existing?.systemPromptOverride.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(if (existing == null) "添加模型" else "编辑模型") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(modelId, { modelId = it; if (!editedNameManually) displayName = it }, Modifier.fillMaxWidth(), label = { Text("模型 ID（必填）") }, placeholder = { Text("如 deepseek-flash / glm-4.6v-flash / gemini-2.5-flash") }, singleLine = true)
                OutlinedTextField(displayName, { displayName = it; editedNameManually = it.isNotBlank() }, Modifier.fillMaxWidth(), label = { Text("显示名称") }, singleLine = true)
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("支持图片输入（👁️ 视觉模型）", style = MaterialTheme.typography.bodyMedium); Switch(supportsVision, { supportsVision = it })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(tempStr, { tempStr = it }, Modifier.weight(1f), label = { Text("Temperature") }, placeholder = { Text("留空默认") }, singleLine = true)
                    OutlinedTextField(maxTokensStr, { maxTokensStr = it }, Modifier.weight(1f), label = { Text("Max Tokens") }, placeholder = { Text("留空默认") }, singleLine = true)
                }
                OutlinedTextField(systemPrompt, { systemPrompt = it }, Modifier.fillMaxWidth(), label = { Text("模型专属 System Prompt（可选）") }, placeholder = { Text("留空则沿用首页全局默认提示词") }, maxLines = 4)
            }
        },
        confirmButton = {
            Button(enabled = modelId.isNotBlank(), onClick = {
                val id = modelId.trim()
                onSave(ModelEntity(existing?.id ?: 0L, providerId, displayName.trim().ifBlank { id }, id, supportsVision, tempStr.trim().toFloatOrNull(), maxTokensStr.trim().toIntOrNull(), systemPrompt.trim(), existing?.enabled ?: true, existing?.sortOrder ?: 0))
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } }
    )
}

@Composable
private fun RemoteModelsPickerDialog(providerName: String, remoteModels: List<RemoteModel>, onDismiss: () -> Unit, onConfirm: (List<RemoteModel>) -> Unit) {
    var query by remember { mutableStateOf("") }
    val selectedIds = remember { mutableStateMapOf<String, Boolean>() }
    val filtered = remember(remoteModels, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) remoteModels else remoteModels.filter { it.id.lowercase().contains(q) || it.displayName.lowercase().contains(q) }
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("从 $providerName 勾选模型（共 ${remoteModels.size} 个）") },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("搜索过滤模型 ID（如 gemini / flash / vl）") }, singleLine = true)
                Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    filtered.forEach { r ->
                        val checked = selectedIds[r.id] == true
                        Row(Modifier.fillMaxWidth().clickable { selectedIds[r.id] = !checked }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked, { selectedIds[r.id] = it })
                            Column(Modifier.weight(1f)) {
                                Text("${if (r.supportsVisionHint) "👁️" else "📄"} ${r.displayName}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (r.displayName != r.id) Text(r.id, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { val chosen = remoteModels.filter { selectedIds[it.id] == true }; Button({ onConfirm(chosen) }, enabled = chosen.isNotEmpty()) { Text("加入已选 (${chosen.size})") } },
        dismissButton = { TextButton(onDismiss) { Text("取消") } }
    )
}
