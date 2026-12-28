package com.nemetron.ai

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.*
import java.io.IOException
import java.util.concurrent.TimeUnit

class AiClient(private val store: SecureStore) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(75, TimeUnit.SECONDS)
        .build()
    private val base = "https://generativelanguage.googleapis.com/v1beta"
    val defaultModel = "gemini-3.6-flash"

    private fun request(url: String): Request.Builder {
        val key = store.getGeminiKey() ?: throw IOException("Добавьте Gemini API Key в приложении на телефоне")
        return Request.Builder().url(url).header("x-goog-api-key", key)
    }

    private fun check(response: Response, body: String) {
        if (!response.isSuccessful) {
            val detail = runCatching { JSONObject(body).optJSONObject("error")?.optString("message") }.getOrNull()
            val message = when (response.code) {
                401, 403 -> "Gemini отклонил API-ключ или доступ к проекту (HTTP ${response.code})"
                404 -> "Модель Gemini 3.6 Flash не найдена для этого API-ключа (HTTP 404)"
                429 -> "Достигнут лимит запросов Gemini (HTTP 429)"
                503 -> "Gemini временно недоступна (HTTP 503). Попробуйте позже."
                else -> "Ошибка Gemini API: HTTP ${response.code}"
            }
            throw IOException(if (!detail.isNullOrBlank()) "$message: $detail" else message)
        }
    }

    fun test() {
        val req = request("$base/models?pageSize=100").build()
        http.newCall(req).execute().use { response ->
            val body = response.body?.string().orEmpty()
            check(response, body)
            val models = JSONObject(body).getJSONArray("models")
            val available = (0 until models.length()).map { models.getJSONObject(it) }
                .any { it.optString("name") == "models/$defaultModel" &&
                    it.optString("supportedGenerationMethods").contains("generateContent") }
            if (!available) throw IOException("Ключ работает, но Gemini 3.6 Flash не найдена в доступных моделях")
        }
    }

    // Use a bounded, ordinary JSON response. The watch still displays it as a
    // typewriter stream, but the phone no longer depends on fragile SSE parsing.
    fun generate(messages: JSONArray): String {
        if (messages.length() == 0) throw IOException("Пустой запрос от часов")
        val contents = JSONArray((0 until messages.length()).map { i ->
            val item = messages.getJSONObject(i)
            val text = item.optString("text")
            if (text.isBlank()) null else JSONObject()
                .put("role", if (item.optString("role") == "user") "user" else "model")
                .put("parts", JSONArray().put(JSONObject().put("text", text)))
        }.filterNotNull())
        if (contents.length() == 0) throw IOException("Вопрос пустой")
        val body = JSONObject()
            .put("contents", contents)
            .put("generationConfig", JSONObject().put("maxOutputTokens", 1024))
        val req = request("$base/models/$defaultModel:generateContent")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            check(response, raw)
            val json = JSONObject(raw)
            val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
                ?: throw IOException("Gemini вернула пустой ответ")
            val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
                ?: throw IOException("Gemini не вернула текст. Причина: ${candidate.optString("finishReason", "неизвестно")}")
            val result = buildString {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    if (!part.optBoolean("thought")) append(part.optString("text"))
                }
            }.trim()
            if (result.isBlank()) {
                val reason = candidate.optString("finishReason", "пустой ответ")
                throw IOException("Gemini не прислала текст (причина: $reason)")
            }
            return result
        }
    }
}
