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

/** An editor snapshot must agree with the independent cursor and selection reads. */
internal data class PluginDocument(val text: String, val start: Int, val end: Int) {
    val from get() = if (start == end) 0 else start
    val to get() = if (start == end) text.length else end
    val target get() = text.substring(from, to)

    fun fits(result: String, removed: Int = to - from) = result.length <= LIMIT - text.length + removed

    fun replacedBy(result: String): PluginDocument {
        require(fits(result))
        val cursor = from + result.length
        return PluginDocument(text.replaceRange(from, to, result), cursor, cursor)
    }

    companion object {
        const val LIMIT = 65536

        fun verified(
            text: String, offset: Int, first: Int, last: Int,
            selected: String?, before: String?, after: String?,
        ): PluginDocument? {
            val lo = minOf(first, last)
            val hi = maxOf(first, last)
            if (offset != 0 || text.length > LIMIT || lo < 0 || hi > text.length) return null
            if (text.substring(lo, hi) != selected.orEmpty()) return null
            if (before != text.substring(0, lo) || after != text.substring(hi)) return null
            return PluginDocument(text, lo, hi)
        }
    }
}

internal data class LastPluginReplacement(val original: PluginDocument, val result: String) {
    val expected = original.replacedBy(result)
}

interface KeyboardPlugin {
    val id: String
    val shortBadge: String
    fun isVisible(isSensitiveField: Boolean): Boolean
    fun resolveTrigger(isSensitiveField: Boolean): PluginTriggerAction
}

class DeepSeekPlugin(
    private val configProvider: () -> DeepSeekConfig,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .callTimeout(60, TimeUnit.SECONDS)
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

    fun cancelRequests() = httpClient.dispatcher.cancelAll()

    fun execute(
        inputText: String,
        preset: PromptPreset,
        isSensitiveField: Boolean,
        config: DeepSeekConfig = configProvider(),
    ): String {
        if (isSensitiveField) {
            throw AnjiException(
                AnjiErrorCode.DEEPSEEK_SENSITIVE_FIELD,
                "DeepSeek plugin is blocked in password or sensitive fields",
            )
        }
        val cfg = config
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
            if (!resp.isSuccessful) {
                throw AnjiException(
                    AnjiErrorCode.DEEPSEEK_HTTP,
                    "DeepSeek server returned HTTP ${resp.code}",
                )
            }
            val source = resp.body.source()
            if (source.request(2L * 1024 * 1024 + 1)) {
                throw AnjiException(AnjiErrorCode.DEEPSEEK_LIMIT, "Response too large")
            }
            return parseCompletionText(resp.body.string())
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
                throw AnjiException(AnjiErrorCode.DEEPSEEK_NO_CHOICES, "Server returned no choices")
            }
            val first = choices.optJSONObject(0)
            if (first != null && first.has("finish_reason") && first.optString("finish_reason") != "stop") {
                throw AnjiException(AnjiErrorCode.DEEPSEEK_INCOMPLETE, "Incomplete response")
            }
            val content = (first?.optJSONObject("message")?.opt("content") as? String)?.trim().orEmpty()
            if (content.isEmpty()) {
                throw AnjiException(AnjiErrorCode.DEEPSEEK_EMPTY, "Server returned empty completion text")
            }
            if (first?.opt("finish_reason") != "stop") {
                throw AnjiException(AnjiErrorCode.DEEPSEEK_INCOMPLETE, "Missing completion status")
            }
            return content
        }
    }
}
