package com.screenask.provider

import com.screenask.data.db.ApiProtocol

/**
 * 供应商一键预置模板（填好官方 Base URL 与常见视觉模型，用户只需填入自己的 API Key）
 */
data class PresetModelSpec(
    val displayName: String,
    val modelId: String,
    val supportsVision: Boolean
)

data class ProviderPreset(
    val name: String,
    val protocol: ApiProtocol,
    val baseUrl: String,
    val hint: String,
    val suggestedModels: List<PresetModelSpec>
)

object PresetProviders {
    val all: List<ProviderPreset> = listOf(
        ProviderPreset(
            name = "Google Gemini（原生）",
            protocol = ApiProtocol.GEMINI_NATIVE,
            baseUrl = "https://generativelanguage.googleapis.com",
            hint = "使用 Gemini 原生接口与 x-goog-api-key，支持图片与思考流",
            suggestedModels = listOf(
                PresetModelSpec("Gemini 2.5 Flash", "gemini-2.5-flash", true),
                PresetModelSpec("Gemini 2.5 Pro", "gemini-2.5-pro", true),
                PresetModelSpec("Gemini 2.0 Flash", "gemini-2.0-flash", true)
            )
        ),
        ProviderPreset(
            name = "OpenAI",
            protocol = ApiProtocol.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            hint = "官方 OpenAI 接口",
            suggestedModels = listOf(
                PresetModelSpec("GPT-4o", "gpt-4o", true),
                PresetModelSpec("GPT-4o mini", "gpt-4o-mini", true)
            )
        ),
        ProviderPreset(
            name = "通义千问（DashScope）",
            protocol = ApiProtocol.OPENAI_COMPATIBLE,
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            hint = "阿里云百炼 OpenAI 兼容接口，推荐 Qwen-VL 系列看图解题",
            suggestedModels = listOf(
                PresetModelSpec("Qwen-VL-Max", "qwen-vl-max-latest", true),
                PresetModelSpec("Qwen-VL-Plus", "qwen-vl-plus-latest", true)
            )
        ),
        ProviderPreset(
            name = "DeepSeek",
            protocol = ApiProtocol.OPENAI_COMPATIBLE,
            baseUrl = "https://api.deepseek.com/v1",
            hint = "官方 V4.1-Flash 的 API 模型 ID 为 deepseek-flash（原生支持看图 + 思考模式）",
            suggestedModels = listOf(
                PresetModelSpec("DeepSeek V4.1 Flash（看图）", "deepseek-flash", true),
                PresetModelSpec("DeepSeek V4 Pro（纯文本）", "deepseek-v4-pro", false)
            )
        ),
        ProviderPreset(
            name = "硅基流动（SiliconFlow）",
            protocol = ApiProtocol.OPENAI_COMPATIBLE,
            baseUrl = "https://api.siliconflow.cn/v1",
            hint = "国内直连多模态模型聚合平台",
            suggestedModels = listOf(
                PresetModelSpec("Qwen2.5-VL-72B", "Qwen/Qwen2.5-VL-72B-Instruct", true),
                PresetModelSpec("Qwen2.5-VL-32B", "Qwen/Qwen2.5-VL-32B-Instruct", true)
            )
        ),
        ProviderPreset(
            name = "智谱 GLM",
            protocol = ApiProtocol.OPENAI_COMPATIBLE,
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            hint = "GLM-4.6V-Flash / GLM-4V-Flash 支持免费拍照解题",
            suggestedModels = listOf(
                PresetModelSpec("GLM-4.6V-Flash（免费）", "glm-4.6v-flash", true),
                PresetModelSpec("GLM-4V-Flash（免费）", "glm-4v-flash", true),
                PresetModelSpec("GLM-4V-Plus", "glm-4v-plus", true)
            )
        ),
        ProviderPreset(
            name = "Kimi（Moonshot）",
            protocol = ApiProtocol.OPENAI_COMPATIBLE,
            baseUrl = "https://api.moonshot.cn/v1",
            hint = "Moonshot 视觉接口",
            suggestedModels = listOf(
                PresetModelSpec("Moonshot Vision 8K", "moonshot-v1-8k-vision-preview", true)
            )
        ),
        ProviderPreset(
            name = "豆包（火山方舟）",
            protocol = ApiProtocol.OPENAI_COMPATIBLE,
            baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
            hint = "模型 ID 请填写火山方舟推理接入点 ID（ep-...）",
            suggestedModels = emptyList()
        ),
        ProviderPreset(
            name = "OpenRouter",
            protocol = ApiProtocol.OPENAI_COMPATIBLE,
            baseUrl = "https://openrouter.ai/api/v1",
            hint = "聚合多厂商模型，支持一键拉取模型列表",
            suggestedModels = listOf(
                PresetModelSpec("Gemini 2.5 Flash (OR)", "google/gemini-2.5-flash", true),
                PresetModelSpec("GPT-4o (OR)", "openai/gpt-4o", true)
            )
        ),
        ProviderPreset(
            name = "局域网 Ollama / LM Studio",
            protocol = ApiProtocol.OPENAI_COMPATIBLE,
            baseUrl = "http://192.168.1.100:11434/v1",
            hint = "本地局域网模型，可留空 API Key",
            suggestedModels = listOf(
                PresetModelSpec("Qwen2.5-VL (本地)", "qwen2.5vl:7b", true)
            )
        ),
        ProviderPreset(
            name = "自定义 OpenAI 兼容中转站",
            protocol = ApiProtocol.OPENAI_COMPATIBLE,
            baseUrl = "",
            hint = "支持任意兼容 /chat/completions 的中转站",
            suggestedModels = emptyList()
        )
    )
}
