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
        .readTimeout(110, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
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

    fun generate(messages: JSONArray, provider: String, model: String): String {
        return when (provider) {
            "groq" -> generateGroq(messages, model)
            "deepseek" -> generateDeepSeek(messages)
            else -> generate(messages)
        }
    }

    fun testDeepSeek(): String {
        val key = store.getDeepSeekKey() ?: throw IOException("Добавьте DeepSeek API Key")
        val req = Request.Builder().url("https://api.deepseek.com/user/balance")
            .header("Authorization", "Bearer $key").build()
        http.newCall(req).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException(deepSeekError(response.code))
            val json = JSONObject(raw)
            val balances = json.optJSONArray("balance_infos") ?: JSONArray()
            val summary = (0 until balances.length()).mapNotNull { i ->
                balances.optJSONObject(i)?.let { b -> b.optString("total_balance") + " " + b.optString("currency") }
            }.joinToString(", ")
            return if (json.optBoolean("is_available")) "Ключ принят. Баланс: " + summary
                else "Ключ принят, но баланс недоступен: " + summary
        }
    }

    private fun deepSeekError(code: Int): String = when (code) {
        401, 403 -> "DeepSeek отклонил API-ключ или доступ (HTTP $code)"
        402 -> "Недостаточно средств на балансе DeepSeek (HTTP 402)"
        429 -> "Достигнут лимит запросов DeepSeek (HTTP 429)"
        503 -> "DeepSeek временно недоступен (HTTP 503)"
        else -> "Ошибка DeepSeek API: HTTP $code"
    }

    private fun generateDeepSeek(messages: JSONArray): String {
        val key = store.getDeepSeekKey() ?: throw IOException("Добавьте DeepSeek API Key на телефоне")
        val chat = JSONArray().put(JSONObject().put("role", "system")
            .put("content", "Ты Nemetron AI, полезный ассистент. Отвечай на языке пользователя. Давай понятные, безопасные ответы соразмерно вопросу."))
        for (i in 0 until messages.length()) {
            val item = messages.getJSONObject(i)
            val text = item.optString("text")
            if (text.isNotBlank()) chat.put(JSONObject()
                .put("role", if (item.optString("role") == "user") "user" else "assistant").put("content", text))
        }
        if (chat.length() <= 1) throw IOException("Вопрос пустой")
        val body = JSONObject().put("model", "deepseek-flash").put("messages", chat)
            .put("thinking", JSONObject().put("type", "disabled"))
            .put("max_tokens", 3072).put("stream", false)
        val req = Request.Builder().url("https://api.deepseek.com/chat/completions")
            .header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException(deepSeekError(response.code))
            val result = JSONObject(raw).optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("message")?.optString("content").orEmpty().trim()
            if (result.isBlank() || result == "null") throw IOException("DeepSeek не вернул текст ответа")
            return result
        }
    }

    fun testGroq() {
        val history = JSONArray().put(JSONObject().put("role", "user").put("text", "Ответь одним словом: работает"))
        generateGroq(history, "openai/gpt-oss-20b")
    }

    private fun generateGroq(messages: JSONArray, model: String): String {
        val key = store.getGroqKey() ?: throw IOException("Добавьте Groq API Key в приложении на телефоне")
        val chat = JSONArray().put(JSONObject().put("role", "system").put("content", "Ты Nemetron AI — понятный и полезный ассистент. При необходимости отвечай подробно, соразмерно вопросу. Отвечай на русском, если пользователь пишет по-русски."))
        for (i in 0 until messages.length()) {
            val item = messages.getJSONObject(i)
            val text = item.optString("text")
            if (text.isNotBlank()) chat.put(JSONObject().put("role", if (item.optString("role") == "user") "user" else "assistant").put("content", text))
        }
        if (chat.length() <= 1) throw IOException("Вопрос пустой")
        val body = JSONObject().put("model", model.ifBlank { "openai/gpt-oss-20b" }).put("messages", chat)
            .put("max_tokens", 3072).put("temperature", 0.7).put("stream", false)
        val req = Request.Builder().url("https://api.groq.com/openai/v1/chat/completions")
            .header("Authorization", "Bearer $key").header("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }.getOrNull()
                val reason = when (response.code) {
                    401, 403 -> "Groq отклонил ключ или доступ (HTTP ${response.code})"
                    404 -> "Модель Groq не найдена или больше не доступна (HTTP 404)"
                    413, 429 -> "Превышен лимит Groq или размер запроса (HTTP ${response.code})"
                    503 -> "Groq временно недоступен (HTTP 503)"
                    else -> "Ошибка Groq API: HTTP ${response.code}"
                }
                throw IOException(if (!detail.isNullOrBlank()) "$reason: $detail" else reason)
            }
            val result = JSONObject(raw).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty().trim()
            if (result.isBlank()) throw IOException("Groq не вернул текст ответа")
            return result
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
            .put("generationConfig", JSONObject().put("maxOutputTokens", 3072))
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
