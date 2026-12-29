package com.screenask.ui.providers

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import com.screenask.data.db.ApiProtocol
import com.screenask.data.db.ModelEntity
import com.screenask.data.db.ProviderEntity
import com.screenask.data.db.ProviderWithModels
import com.screenask.provider.LlmException
import com.screenask.provider.PresetModelSpec
import com.screenask.provider.PresetProviders
import com.screenask.provider.ProviderPreset
import com.screenask.provider.RemoteModel
import kotlinx.coroutines.launch

/**
 * 多模型供应商与模型管理页（支持 Google Gemini 原生 + OpenAI 兼容协议）：
 * - 一键预置主流模板，API Key 经 Android Keystore AES-256-GCM 加密落盘并掩码展示；
 * - 支持一键拉取 /models 列表勾选加入、单模型实时连接测速（显示首字耗时 ms）、手动增改删与启停。
 */
@Composable
fun ProvidersScreen(
    container: AppContainer,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = container.providerRepository
    val providersWithModels by repo.providersWithModelsFlow.collectAsState(initial = emptyList())

    var showProviderEditor by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<ProviderEntity?>(null) }
    var initialPresetForNew by remember { mutableStateOf<ProviderPreset?>(null) }

    var editingModelTarget by remember { mutableStateOf<Pair<Long, ModelEntity?>?>(null) }
    var deletingProvider by remember { mutableStateOf<ProviderEntity?>(null) }

    // 远端拉取模型状态
    var fetchingProviderId by remember { mutableStateOf<Long?>(null) }
    var fetchedModelsDialog by remember { mutableStateOf<Pair<ProviderEntity, List<RemoteModel>>?>(null) }

    // 单模型测速状态（key = modelDbId）
    val testingModels = remember { mutableStateMapOf<Long, Boolean>() }
    val testResultLabels = remember { mutableStateMapOf<Long, String>() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier.widthIn(max = 820.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 顶部快速新增入口（Google Gemini 原生 & OpenAI 兼容）
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "模型供应商与 API 管理",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "所有 API Key 均通过 Android Keystore（AES-256-GCM）本地加密保存，不上传第三方服务器。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(onClick = {
                            editingProvider = null
                            initialPresetForNew = PresetProviders.all.first {
                                it.protocol == ApiProtocol.GEMINI_NATIVE
                            }
                            showProviderEditor = true
                        }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(" 添加 Google Gemini（原生）")
                        }
                        OutlinedButton(onClick = {
                            editingProvider = null
                            initialPresetForNew = PresetProviders.all.first {
                                it.protocol == ApiProtocol.OPENAI_COMPATIBLE
                            }
                            showProviderEditor = true
                        }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(" 添加 OpenAI 兼容供应商")
                        }
                    }
                }
            }

            if (providersWithModels.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "尚未添加任何模型供应商",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "点击上方按钮一键选用 Google Gemini 原生模板，或通义千问 / DeepSeek / OpenAI / 硅基流动 / OpenRouter / 局域网 Ollama 模板，填入 API Key 即可在悬浮窗里直接圈题解题。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                providersWithModels.forEach { group ->
                    ProviderCard(
                        group = group,
                        maskedKey = repo.maskStoredKey(group.provider.encryptedApiKey),
                        isFetchingModels = fetchingProviderId == group.provider.id,
                        testingModels = testingModels,
                        testResultLabels = testResultLabels,
                        onToggleProvider = { enabled ->
                            scope.launch { repo.toggleProviderEnabled(group.provider, enabled) }
                        },
                        onEditProvider = {
                            editingProvider = group.provider
                            initialPresetForNew = null
                            showProviderEditor = true
                        },
                        onDeleteProvider = { deletingProvider = group.provider },
                        onFetchModels = {
                            fetchingProviderId = group.provider.id
                            scope.launch {
                                try {
                                    val remote = repo.fetchRemoteModels(group.provider)
                                    if (remote.isEmpty()) {
                                        Toast.makeText(context, "远端未返回可用模型列表，可手动添加模型 ID", Toast.LENGTH_LONG).show()
                                    } else {
                                        fetchedModelsDialog = group.provider to remote
                                    }
                                } catch (e: LlmException) {
                                    Toast.makeText(context, e.userMessage, Toast.LENGTH_LONG).show()
                                } catch (e: Exception) {
                                    Toast.makeText(context, "拉取模型失败：${e.localizedMessage}", Toast.LENGTH_LONG).show()
                                } finally {
                                    fetchingProviderId = null
                                }
                            }
                        },
                        onAddModel = { editingModelTarget = group.provider.id to null },
                        onEditModel = { model -> editingModelTarget = group.provider.id to model },
                        onDeleteModel = { model ->
                            scope.launch { repo.deleteModel(model) }
                        },
                        onToggleModel = { model, enabled ->
                            scope.launch { repo.saveModel(model.copy(enabled = enabled)) }
                        },
                        onTestModel = { model ->
                            testingModels[model.id] = true
                            testResultLabels[model.id] = "测试中…"
                            scope.launch {
                                try {
                                    val latencyMs = repo.testModelConnection(group.provider, model.modelId)
                                    testResultLabels[model.id] = "✅ ${latencyMs}ms"
                                } catch (e: LlmException) {
                                    testResultLabels[model.id] = "❌ 失败"
                                    Toast.makeText(context, e.userMessage, Toast.LENGTH_LONG).show()
                                } catch (e: Exception) {
                                    testResultLabels[model.id] = "❌ 异常"
                                    Toast.makeText(context, "测速异常：${e.localizedMessage}", Toast.LENGTH_LONG).show()
                                } finally {
                                    testingModels[model.id] = false
                                }
                            }
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }

    // 新增 / 编辑供应商弹窗
    if (showProviderEditor) {
        ProviderEditorDialog(
            existing = editingProvider,
            initialPreset = initialPresetForNew,
            existingMaskedKey = editingProvider?.let { repo.maskStoredKey(it.encryptedApiKey) },
            onDismiss = { showProviderEditor = false },
            onSave = { name, protocol, baseUrl, plainKeyOrNull, customHeaders, presetModels ->
                showProviderEditor = false
                scope.launch {
                    val existing = editingProvider
                    if (existing == null) {
                        repo.createProvider(
                            name = name,
                            protocol = protocol,
                            baseUrl = baseUrl,
                            plainApiKey = plainKeyOrNull.orEmpty(),
                            customHeadersJson = customHeaders,
                            initialModels = presetModels
                        )
                    } else {
                        repo.updateProvider(
                            existing = existing,
                            name = name,
                            protocol = protocol,
                            baseUrl = baseUrl,
                            newPlainApiKey = plainKeyOrNull,
                            customHeadersJson = customHeaders,
                            enabled = existing.enabled
                        )
                    }
                }
            }
        )
    }

    // 新增 / 编辑模型弹窗
    editingModelTarget?.let { (providerId, existingModel) ->
        ModelEditorDialog(
            providerId = providerId,
            existing = existingModel,
            onDismiss = { editingModelTarget = null },
            onSave = { updated ->
                editingModelTarget = null
                scope.launch { repo.saveModel(updated) }
            }
        )
    }

    // 拉取远端模型勾选弹窗
    fetchedModelsDialog?.let { (provider, remoteModels) ->
        RemoteModelsPickerDialog(
            providerName = provider.name,
            remoteModels = remoteModels,
            onDismiss = { fetchedModelsDialog = null },
            onConfirm = { selected ->
                fetchedModelsDialog = null
                scope.launch {
                    repo.addRemoteModelsToProvider(provider.id, selected)
                    Toast.makeText(context, "已加入 ${selected.size} 个模型", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    // 删除供应商二次确认
    deletingProvider?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingProvider = null },
            title = { Text("删除供应商") },
            text = { Text("确定要删除「${target.name}」及其下属全部模型配置吗？") },
            confirmButton = {
                Button(onClick = {
                    val toDelete = target
                    deletingProvider = null
                    scope.launch { repo.deleteProvider(toDelete) }
                }) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingProvider = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun ProviderCard(
    group: ProviderWithModels,
    maskedKey: String,
    isFetchingModels: Boolean,
    testingModels: Map<Long, Boolean>,
    testResultLabels: Map<Long, String>,
    onToggleProvider: (Boolean) -> Unit,
    onEditProvider: () -> Unit,
    onDeleteProvider: () -> Unit,
    onFetchModels: () -> Unit,
    onAddModel: () -> Unit,
    onEditModel: (ModelEntity) -> Unit,
    onDeleteModel: (ModelEntity) -> Unit,
    onToggleModel: (ModelEntity, Boolean) -> Unit,
    onTestModel: (ModelEntity) -> Unit
) {
    val provider = group.provider
    val models = group.sortedModels

    Card(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = provider.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (provider.apiProtocol == ApiProtocol.GEMINI_NATIVE) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            }
                        ) {
                            Text(
                                text = provider.apiProtocol.label,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = provider.baseUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "API Key：$maskedKey",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Switch(checked = provider.enabled, onCheckedChange = onToggleProvider)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = onFetchModels, enabled = !isFetchingModels) {
                    if (isFetchingModels) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text(" 拉取中…", fontSize = 12.sp)
                    } else {
                        Text("一键拉取模型", fontSize = 12.sp)
                    }
                }
                OutlinedButton(onClick = onAddModel) {
                    Text("+ 添加模型", fontSize = 12.sp)
                }
                TextButton(onClick = onEditProvider) {
                    Text("编辑", fontSize = 12.sp)
                }
                TextButton(onClick = onDeleteProvider) {
                    Text("删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }

            if (models.isEmpty()) {
                Text(
                    text = "暂无模型，可点击「一键拉取模型」或「+ 添加模型」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    models.forEach { model ->
                        val isTesting = testingModels[model.id] == true
                        val testLabel = testResultLabels[model.id]
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${if (model.supportsVision) "👁️" else "📄"} ${model.displayName}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = buildString {
                                        append(model.modelId)
                                        if (!testLabel.isNullOrBlank()) {
                                            append("  ·  ")
                                            append(testLabel)
                                        }
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            TextButton(
                                onClick = { onTestModel(model) },
                                enabled = !isTesting
                            ) {
                                Text(if (isTesting) "…" else "测速", fontSize = 12.sp)
                            }
                            IconButton(onClick = { onEditModel(model) }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Default.Edit, contentDescription = "编辑模型", modifier = Modifier.size(16.dp))
                            }
                            IconButton(onClick = { onDeleteModel(model) }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Default.Delete, contentDescription = "删除模型", modifier = Modifier.size(16.dp))
                            }
                            Switch(
                                checked = model.enabled,
                                onCheckedChange = { onToggleModel(model, it) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderEditorDialog(
    existing: ProviderEntity?,
    initialPreset: ProviderPreset?,
    existingMaskedKey: String?,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        protocol: ApiProtocol,
        baseUrl: String,
        plainKeyOrNull: String?,
        customHeadersJson: String,
        presetModels: List<PresetModelSpec>
    ) -> Unit
) {
    var name by remember { mutableStateOf(existing?.name ?: initialPreset?.name.orEmpty()) }
    var protocol by remember {
        mutableStateOf(existing?.apiProtocol ?: initialPreset?.protocol ?: ApiProtocol.GEMINI_NATIVE)
    }
    var baseUrl by remember { mutableStateOf(existing?.baseUrl ?: initialPreset?.baseUrl.orEmpty()) }
    var apiKeyInput by remember { mutableStateOf("") }
    var showKeyPlaintext by remember { mutableStateOf(false) }
    var customHeadersJson by remember { mutableStateOf(existing?.customHeadersJson.orEmpty()) }
    var selectedPresetModels by remember {
        mutableStateOf(if (existing == null) initialPreset?.suggestedModels.orEmpty() else emptyList())
    }
    var presetHint by remember { mutableStateOf(initialPreset?.hint.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "添加模型供应商" else "编辑供应商") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (existing == null) {
                    Text(
                        text = "一键套用预置模板：",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PresetProviders.all.forEach { preset ->
                            AssistChip(
                                onClick = {
                                    name = preset.name
                                    protocol = preset.protocol
                                    baseUrl = preset.baseUrl
                                    selectedPresetModels = preset.suggestedModels
                                    presetHint = preset.hint
                                },
                                label = { Text(preset.name, fontSize = 12.sp) }
                            )
                        }
                    }
                    if (presetHint.isNotBlank()) {
                        Text(
                            text = presetHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // 协议选择（Google Gemini 原生 / OpenAI 兼容）
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = protocol == ApiProtocol.GEMINI_NATIVE,
                        onClick = {
                            protocol = ApiProtocol.GEMINI_NATIVE
                            if (baseUrl.isBlank()) {
                                baseUrl = "https://generativelanguage.googleapis.com"
                            }
                        },
                        label = { Text("Google Gemini 原生") }
                    )
                    FilterChip(
                        selected = protocol == ApiProtocol.OPENAI_COMPATIBLE,
                        onClick = { protocol = ApiProtocol.OPENAI_COMPATIBLE },
                        label = { Text("OpenAI 兼容") }
                    )
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("供应商名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL") },
                    placeholder = {
                        Text(
                            if (protocol == ApiProtocol.GEMINI_NATIVE) {
                                "https://generativelanguage.googleapis.com"
                            } else {
                                "https://api.openai.com/v1"
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = {
                        Text(
                            if (existing == null) "API Key（本地加密存储）"
                            else "新 API Key（留空保持原密钥不变）"
                        )
                    },
                    placeholder = {
                        Text(existingMaskedKey ?: "粘贴 API Key（局域网 Ollama 可留空）")
                    },
                    visualTransformation = if (showKeyPlaintext) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        TextButton(onClick = { showKeyPlaintext = !showKeyPlaintext }) {
                            Text(if (showKeyPlaintext) "隐藏" else "显示", fontSize = 11.sp)
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = customHeadersJson,
                    onValueChange = { customHeadersJson = it },
                    label = { Text("自定义请求头 JSON（可选）") },
                    placeholder = { Text("{\"HTTP-Referer\":\"https://example.com\"}") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )

                if (existing == null && selectedPresetModels.isNotEmpty()) {
                    Text(
                        text = "保存后将自动预填 ${selectedPresetModels.size} 个常用模型（也可稍后一键拉取最新列表）。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val keyToSave = if (existing == null) {
                        apiKeyInput
                    } else {
                        apiKeyInput.takeIf { it.isNotBlank() }
                    }
                    onSave(
                        name.trim().ifBlank { protocol.label },
                        protocol,
                        baseUrl.trim(),
                        keyToSave,
                        customHeadersJson.trim(),
                        selectedPresetModels
                    )
                },
                enabled = baseUrl.isNotBlank()
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun ModelEditorDialog(
    providerId: Long,
    existing: ModelEntity?,
    onDismiss: () -> Unit,
    onSave: (ModelEntity) -> Unit
) {
    var displayName by remember { mutableStateOf(existing?.displayName.orEmpty()) }
    var modelId by remember { mutableStateOf(existing?.modelId.orEmpty()) }
    var supportsVision by remember { mutableStateOf(existing?.supportsVision ?: true) }
    var temperatureStr by remember { mutableStateOf(existing?.temperature?.toString().orEmpty()) }
    var maxTokensStr by remember { mutableStateOf(existing?.maxTokens?.toString().orEmpty()) }
    var systemPromptOverride by remember { mutableStateOf(existing?.systemPromptOverride.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "添加模型" else "编辑模型") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = modelId,
                    onValueChange = {
                        modelId = it
                        if (displayName.isBlank()) {
                            displayName = it
                        }
                    },
                    label = { Text("模型 ID（必填）") },
                    placeholder = { Text("如 gemini-2.5-flash / gpt-4o / qwen-vl-max") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("显示名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("支持图片输入（👁️ 视觉模型）", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = supportsVision, onCheckedChange = { supportsVision = it })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = temperatureStr,
                        onValueChange = { temperatureStr = it },
                        label = { Text("Temperature") },
                        placeholder = { Text("留空默认") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = maxTokensStr,
                        onValueChange = { maxTokensStr = it },
                        label = { Text("Max Tokens") },
                        placeholder = { Text("留空默认") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = systemPromptOverride,
                    onValueChange = { systemPromptOverride = it },
                    label = { Text("模型专属 System Prompt（可选）") },
                    placeholder = { Text("留空则沿用首页全局默认提示词") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanId = modelId.trim()
                    onSave(
                        ModelEntity(
                            id = existing?.id ?: 0L,
                            providerId = providerId,
                            displayName = displayName.trim().ifBlank { cleanId },
                            modelId = cleanId,
                            supportsVision = supportsVision,
                            temperature = temperatureStr.trim().toFloatOrNull(),
                            maxTokens = maxTokensStr.trim().toIntOrNull(),
                            systemPromptOverride = systemPromptOverride.trim(),
                            enabled = existing?.enabled ?: true,
                            sortOrder = existing?.sortOrder ?: 0
                        )
                    )
                },
                enabled = modelId.isNotBlank()
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun RemoteModelsPickerDialog(
    providerName: String,
    remoteModels: List<RemoteModel>,
    onDismiss: () -> Unit,
    onConfirm: (List<RemoteModel>) -> Unit
) {
    var filterQuery by remember { mutableStateOf("") }
    val selectedIds = remember { mutableStateMapOf<String, Boolean>() }

    val filtered = remember(remoteModels, filterQuery) {
        val q = filterQuery.trim().lowercase()
        if (q.isEmpty()) remoteModels
        else remoteModels.filter {
            it.id.lowercase().contains(q) || it.displayName.lowercase().contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("从 $providerName 勾选模型（共 ${remoteModels.size} 个）") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    label = { Text("搜索过滤模型 ID（如 gemini / flash / vl）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    filtered.forEach { remote ->
                        val checked = selectedIds[remote.id] == true
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedIds[remote.id] = !checked }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { selectedIds[remote.id] = it }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${if (remote.supportsVisionHint) "👁️" else "📄"} ${remote.displayName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (remote.displayName != remote.id) {
                                    Text(
                                        text = remote.id,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val chosen = remoteModels.filter { selectedIds[it.id] == true }
            Button(
                onClick = { onConfirm(chosen) },
                enabled = chosen.isNotEmpty()
            ) {
                Text("加入已选 (${chosen.size})")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}
