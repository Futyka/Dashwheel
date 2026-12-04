package com.openauto.dash

import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.InterruptedIOException
import java.util.Base64

/** Which service answers the AI features that send text or a photo. Entry names are persisted. */
enum class AiProvider(val label: String) {
    GEMINI("Gemini"),
    CLAUDE("Claude"),
    /** Any server speaking OpenAI's chat completions: OpenAI, Mistral, Groq, OpenRouter, Ollama, LM Studio. */
    OPENAI("OpenAI-compatible")
}

/**
 * The one door to the AI for text and photo questions: the driver's chosen
 * provider answers them. A recording always goes to Gemini, the only one that
 * hears speech itself, so voice questions need the Gemini key whatever the pick.
 * Errors come back as [GeminiException] with the HTTP status, so the messages
 * and retry rules written for Gemini ([AiMechanic.describe]) apply to all.
 */
object AiClient {

    const val CLAUDE_MODEL = "claude-opus-5-5"
    private const val CLAUDE_URL = "https://api.anthropic.com/v1/messages"
    private val JSON_TYPE = "application/json".toMediaType()

    suspend fun generate(
        config: AiConfig,
        prompt: String,
        schema: JSONObject? = null,
        budgetMs: Long = GeminiClient.BUDGET_MS,
        audio: ByteArray? = null,
        audioMime: String = "audio/aac"
    ): Result<GeminiReply> {
        if (config.provider == AiProvider.GEMINI || (audio != null && !audioMime.startsWith("image/"))) {
            return GeminiClient.generate(config.apiKey, prompt, schema, budgetMs, audio, audioMime)
        }
        val image = audio?.let { audioMime to Base64.getEncoder().encodeToString(it) }
        val request = when (config.provider) {
            AiProvider.CLAUDE -> claudeRequest(config.claudeKey, prompt, schema, image)
            else -> openAiRequest(config, prompt, schema, image)
        }
        return withTimeoutOrNull(budgetMs) {
            runCatching {
                val call = GeminiClient.client.newCall(request)
                call.await().use { resp ->
                    val text = call.readBody(resp)
                    // Anthropic and OpenAI explain errors in the same {"error": {"message"}} shape as Google.
                    if (!resp.isSuccessful) throw GeminiException(GeminiClient.errorMessage(text) ?: "HTTP ${resp.code}", resp.code)
                    val answer = if (config.provider == AiProvider.CLAUDE) claudeText(text) else openAiText(text)
                    GeminiReply(model(text) ?: config.provider.label, answer ?: throw GeminiException("${config.provider.label} gave an empty answer", resp.code))
                }
            }
        } ?: Result.failure(InterruptedIOException("${config.provider.label} did not answer within ${budgetMs / 1000} s"))
    }

    private fun claudeRequest(key: String, prompt: String, schema: JSONObject?, image: Pair<String, String>?): Request {
        val content = JSONArray()
        image?.let { (mime, data) ->
            content.put(JSONObject().put("type", "image").put("source", JSONObject().put("type", "base64").put("media_type", mime).put("data", data)))
        }
        content.put(JSONObject().put("type", "text").put("text", prompt))
        val body = JSONObject()
            .put("model", CLAUDE_MODEL)
            .put("max_tokens", 16_000)
            // A policy decline is answered again by another model instead of failing.
            .put("fallbacks", "default")
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        if (schema != null) {
            body.put("output_config", JSONObject().put("format", JSONObject().put("type", "json_schema").put("schema", jsonSchema(schema))))
        }
        return Request.Builder().url(CLAUDE_URL)
            .header("x-api-key", key.trim())
            .header("anthropic-version", "2026-10-21")
            .header("anthropic-beta", "server-side-fallback-2026-07-01")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
    }

    private fun openAiRequest(config: AiConfig, prompt: String, schema: JSONObject?, image: Pair<String, String>?): Request {
        val content: Any = if (image == null) prompt else JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:${image.first};base64,${image.second}")))
        val body = JSONObject()
            .put("model", config.openAiModel.trim())
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        if (schema != null) {
            body.put(
                "response_format",
                JSONObject().put("type", "json_schema")
                    .put("json_schema", JSONObject().put("name", "answer").put("strict", false).put("schema", jsonSchema(schema)))
            )
        }
        val builder = Request.Builder().url(config.openAiUrl.trim().trimEnd('/') + "/chat/completions")
            .post(body.toString().toRequestBody(JSON_TYPE))
        // A local server (Ollama, LM Studio) needs no key.
        if (config.openAiKey.isNotBlank()) builder.header("Authorization", "Bearer ${config.openAiKey.trim()}")
        return builder.build()
    }

    /**
     * Gemini's OpenAPI-style schema as standard JSON Schema: lower-case types,
     * "nullable" as a null alternative, closed objects. Array length limits are
     * dropped, which Claude's structured outputs refuse; the prompts still ask for them.
     */
    internal fun jsonSchema(gemini: JSONObject): JSONObject {
        val out = JSONObject()
        for (key in gemini.keys()) {
            val v = gemini.get(key)
            when (key) {
                "type" -> out.put("type", (v as String).lowercase())
                "nullable", "minItems", "maxItems" -> Unit
                "items" -> out.put("items", jsonSchema(v as JSONObject))
                "properties" -> out.put("properties", JSONObject().apply {
                    val props = v as JSONObject
                    for (p in props.keys()) put(p, jsonSchema(props.getJSONObject(p)))
                })
                else -> out.put(key, v)
            }
        }
        if (out.optString("type") == "object") out.put("additionalProperties", false)
        if (gemini.optBoolean("nullable")) {
            return JSONObject().put("anyOf", JSONArray().put(out).put(JSONObject().put("type", "null")))
        }
        return out
    }

    /** Claude's text blocks joined; null for none, or when it declined. */
    internal fun claudeText(json: String): String? = runCatching {
        val o = JSONObject(json)
        if (o.optString("stop_reason") == "refusal") return null
        val blocks = o.getJSONArray("content")
        (0 until blocks.length()).map { blocks.getJSONObject(it) }
            .filter { it.optString("type") == "text" }
            .joinToString("") { it.optString("text") }
    }.getOrNull()?.ifBlank { null }

    internal fun openAiText(json: String): String? = runCatching {
        JSONObject(json).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
    }.getOrNull()?.ifBlank { null }

    private fun model(json: String): String? = runCatching { JSONObject(json).getString("model") }.getOrNull()?.ifBlank { null }
}
