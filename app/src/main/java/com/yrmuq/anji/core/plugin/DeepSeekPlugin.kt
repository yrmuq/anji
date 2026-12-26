package com.yrmuq.anji.core.plugin

import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class PromptPreset(
    val id: String,
    val name: String,
    val prompt: String,
)

data class DeepSeekConfig(
    val enabled: Boolean = false,
    val serverUrl: String = DEFAULT_SERVER_URL,
    val apiKey: String = "",
    val model: String = DEFAULT_MODEL,
    val presets: List<PromptPreset> = emptyList(),
) {
    companion object {
        const val DEFAULT_SERVER_URL = "https://api.deepseek.com/chat/completions"
        const val DEFAULT_MODEL = "deepseek-flash"
        val SUGGESTED_MODELS = listOf("deepseek-flash", "deepseek-chat", "deepseek-reasoner")
    }

    val hasConnectionDetails: Boolean
        get() = serverUrl.trim().isNotEmpty() &&
            apiKey.trim().isNotEmpty() &&
            model.trim().isNotEmpty()

    val isConfigured: Boolean
        get() = enabled &&
            hasConnectionDetails &&
            presets.any { it.name.trim().isNotEmpty() && it.prompt.trim().isNotEmpty() }

    val validPresets: List<PromptPreset>
        get() = presets.filter { it.name.trim().isNotEmpty() && it.prompt.trim().isNotEmpty() }
}

sealed interface PluginTriggerAction {
    data class RunImmediately(val preset: PromptPreset) : PluginTriggerAction
    data class ShowPresetMenu(val presets: List<PromptPreset>) : PluginTriggerAction
    data object Unavailable : PluginTriggerAction
}

data class PluginTextTarget(
    val textToProcess: String,
    val isSelectionOnly: Boolean,
    val originalFullOrSelectedText: String,
)

data class LastPluginReplacement(
    val originalText: String,
    val replacedText: String,
    val wasSelectionOnly: Boolean,
)

interface KeyboardPlugin {
    val id: String
    val shortBadge: String
    fun isVisible(isSensitiveField: Boolean): Boolean
    fun resolveTrigger(isSensitiveField: Boolean): PluginTriggerAction
}

class DeepSeekPlugin(
    private val configProvider: () -> DeepSeekConfig,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build(),
) : KeyboardPlugin {
    override val id: String = "deepseek"
    override val shortBadge: String = "AI"

    override fun isVisible(isSensitiveField: Boolean): Boolean {
        if (isSensitiveField) return false
        return configProvider().isConfigured
    }

    override fun resolveTrigger(isSensitiveField: Boolean): PluginTriggerAction {
        if (isSensitiveField) return PluginTriggerAction.Unavailable
        val cfg = configProvider()
        if (!cfg.isConfigured) return PluginTriggerAction.Unavailable
        val presets = cfg.validPresets
        return when {
            presets.isEmpty() -> PluginTriggerAction.Unavailable
            presets.size == 1 -> PluginTriggerAction.RunImmediately(presets.first())
            else -> PluginTriggerAction.ShowPresetMenu(presets)
        }
    }

    fun selectTextTarget(selectedText: String?, fullFieldText: String?): PluginTextTarget? {
        if (!selectedText.isNullOrEmpty()) {
            return PluginTextTarget(
                textToProcess = selectedText,
                isSelectionOnly = true,
                originalFullOrSelectedText = selectedText,
            )
        }
        if (!fullFieldText.isNullOrEmpty()) {
            return PluginTextTarget(
                textToProcess = fullFieldText,
                isSelectionOnly = false,
                originalFullOrSelectedText = fullFieldText,
            )
        }
        return null
    }

    fun execute(
        inputText: String,
        preset: PromptPreset,
        isSensitiveField: Boolean,
    ): String {
        if (isSensitiveField) {
            throw AnjiException(
                AnjiErrorCode.DEEPSEEK_SENSITIVE_FIELD,
                "DeepSeek plugin is blocked in password or sensitive fields",
            )
        }
        val cfg = configProvider()
        if (!cfg.isConfigured) {
            throw AnjiException(
                AnjiErrorCode.DEEPSEEK_NOT_CONFIGURED,
                "DeepSeek plugin requires server URL, API key, model, and at least one preset",
            )
        }

        val endpoint = normalizeChatCompletionsUrl(cfg.serverUrl)
        val payload = buildRequestPayload(cfg.model.trim(), preset.prompt.trim(), inputText)
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${cfg.apiKey.trim()}")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(mediaType))
            .build()

        val response = try {
            httpClient.newCall(request).execute()
        } catch (e: IOException) {
            throw AnjiException(AnjiErrorCode.DEEPSEEK_NETWORK, "Network request to DeepSeek failed", e)
        }

        response.use { resp ->
            val bodyText = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw AnjiException(
                    AnjiErrorCode.DEEPSEEK_HTTP,
                    "DeepSeek server returned HTTP ${resp.code}",
                )
            }
            return parseCompletionText(bodyText)
        }
    }

    companion object {
        fun normalizeChatCompletionsUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim().trimEnd('/')
            return when {
                trimmed.endsWith("/chat/completions") -> trimmed
                trimmed.endsWith("/v1") -> "$trimmed/chat/completions"
                trimmed == "https://api.deepseek.com" -> "$trimmed/chat/completions"
                else -> trimmed
            }
        }

        fun buildRequestPayload(model: String, systemPrompt: String, userText: String): JSONObject {
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt))
                .put(JSONObject().put("role", "user").put("content", userText))
            return JSONObject()
                .put("model", model)
                .put("messages", messages)
                .put("stream", false)
        }

        fun parseCompletionText(responseBody: String): String {
            val root = try {
                JSONObject(responseBody)
            } catch (e: Exception) {
                throw AnjiException(AnjiErrorCode.DEEPSEEK_RESPONSE, "Invalid JSON response from server", e)
            }
            val choices = root.optJSONArray("choices")
            if (choices == null || choices.length() == 0) {
                throw AnjiException(AnjiErrorCode.DEEPSEEK_RESPONSE, "Server returned no choices")
            }
            val first = choices.optJSONObject(0)
            val content = first?.optJSONObject("message")?.optString("content", "")?.trim().orEmpty()
            if (content.isEmpty()) {
                throw AnjiException(AnjiErrorCode.DEEPSEEK_RESPONSE, "Server returned empty completion text")
            }
            return content
        }
    }
}
