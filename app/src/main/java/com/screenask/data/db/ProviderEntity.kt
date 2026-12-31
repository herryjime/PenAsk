package com.screenask.data.db

import androidx.room.*

enum class ApiProtocol(val label: String) {
    OPENAI_COMPATIBLE("OpenAI 兼容"),
    GEMINI_NATIVE("Google Gemini 原生"),
    ANTHROPIC_NATIVE("Anthropic 原生（M2）");

    companion object {
        fun fromStored(value: String): ApiProtocol = entries.firstOrNull { it.name == value } ?: OPENAI_COMPATIBLE
    }
}

@Entity(tableName = "providers")
data class ProviderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val protocol: String,
    val baseUrl: String,
    val encryptedApiKey: String,
    val customHeadersJson: String = "",
    val enabled: Boolean = true,
    val sortOrder: Int = 0
) {
    val apiProtocol: ApiProtocol get() = ApiProtocol.fromStored(protocol)
}

@Entity(
    tableName = "models",
    foreignKeys = [ForeignKey(ProviderEntity::class, ["id"], ["providerId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["providerId"])]
)
data class ModelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val providerId: Long,
    val displayName: String,
    val modelId: String,
    val supportsVision: Boolean = true,
    val temperature: Float? = null,
    val maxTokens: Int? = null,
    val systemPromptOverride: String = "",
    val enabled: Boolean = true,
    val sortOrder: Int = 0
)

data class ProviderWithModels(
    @Embedded val provider: ProviderEntity,
    @Relation(parentColumn = "id", entityColumn = "providerId") val models: List<ModelEntity>
) {
    val sortedModels: List<ModelEntity> get() = models.sortedWith(compareBy<ModelEntity> { it.sortOrder }.thenBy { it.id })
}
