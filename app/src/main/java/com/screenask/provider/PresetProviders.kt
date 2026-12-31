package com.screenask.provider

import com.screenask.data.db.ApiProtocol

/** 供应商一键预置模板（填好官方 Base URL 与常见视觉模型，用户只需填入自己的 API Key） */
data class PresetModelSpec(val displayName: String, val modelId: String, val supportsVision: Boolean)
data class ProviderPreset(
    val name: String, val protocol: ApiProtocol, val baseUrl: String,
    val hint: String, val suggestedModels: List<PresetModelSpec>
)

object PresetProviders {
    private val OAI = ApiProtocol.OPENAI_COMPATIBLE
    private fun m(name: String, id: String, vision: Boolean = true) = PresetModelSpec(name, id, vision)

    val all: List<ProviderPreset> = listOf(
        ProviderPreset(
            "Google Gemini（原生）", ApiProtocol.GEMINI_NATIVE, "https://generativelanguage.googleapis.com",
            "使用 Gemini 原生接口与 x-goog-api-key，支持图片与思考流",
            listOf(m("Gemini 2.5 Flash", "gemini-2.5-flash"), m("Gemini 2.5 Pro", "gemini-2.5-pro"), m("Gemini 2.0 Flash", "gemini-2.0-flash"))
        ),
        ProviderPreset("OpenAI", OAI, "https://api.openai.com/v1", "官方 OpenAI 接口", listOf(m("GPT-4o", "gpt-4o"), m("GPT-4o mini", "gpt-4o-mini"))),
        ProviderPreset(
            "通义千问（DashScope）", OAI, "https://dashscope.aliyuncs.com/compatible-mode/v1",
            "阿里云百炼 OpenAI 兼容接口，推荐 Qwen-VL 系列看图解题",
            listOf(m("Qwen-VL-Max", "qwen-vl-max-latest"), m("Qwen-VL-Plus", "qwen-vl-plus-latest"))
        ),
        ProviderPreset(
            "DeepSeek", OAI, "https://api.deepseek.com/v1",
            "官方 V4.1-Flash 的 API 模型 ID 为 deepseek-flash（原生支持看图 + 思考模式）",
            listOf(m("DeepSeek V4.1 Flash（看图）", "deepseek-flash", true), m("DeepSeek V4 Pro（纯文本）", "deepseek-v4-pro", false))
        ),
        ProviderPreset(
            "硅基流动（SiliconFlow）", OAI, "https://api.siliconflow.cn/v1", "国内直连多模态模型聚合平台",
            listOf(m("Qwen2.5-VL-72B", "Qwen/Qwen2.5-VL-72B-Instruct"), m("Qwen2.5-VL-32B", "Qwen/Qwen2.5-VL-32B-Instruct"))
        ),
        ProviderPreset(
            "智谱 GLM", OAI, "https://open.bigmodel.cn/api/paas/v4", "GLM-4.6V-Flash / GLM-4V-Flash 支持免费拍照解题",
            listOf(m("GLM-4.6V-Flash（免费）", "glm-4.6v-flash"), m("GLM-4V-Flash（免费）", "glm-4v-flash"), m("GLM-4V-Plus", "glm-4v-plus"))
        ),
        ProviderPreset(
            "Kimi（Moonshot）", OAI, "https://api.moonshot.cn/v1", "Moonshot 视觉接口",
            listOf(m("Moonshot Vision 8K", "moonshot-v1-8k-vision-preview"))
        ),
        ProviderPreset("豆包（火山方舟）", OAI, "https://ark.cn-beijing.volces.com/api/v3", "模型 ID 请填写火山方舟推理接入点 ID（ep-...）", emptyList()),
        ProviderPreset(
            "OpenRouter", OAI, "https://openrouter.ai/api/v1", "聚合多厂商模型，支持一键拉取模型列表",
            listOf(m("Gemini 2.5 Flash (OR)", "google/gemini-2.5-flash"), m("GPT-4o (OR)", "openai/gpt-4o"))
        ),
        ProviderPreset(
            "局域网 Ollama / LM Studio", OAI, "http://192.168.1.100:11434/v1", "本地局域网模型，可留空 API Key",
            listOf(m("Qwen2.5-VL (本地)", "qwen2.5vl:7b"))
        ),
        ProviderPreset("自定义 OpenAI 兼容中转站", OAI, "", "支持任意兼容 /chat/completions 的中转站", emptyList())
    )
}
