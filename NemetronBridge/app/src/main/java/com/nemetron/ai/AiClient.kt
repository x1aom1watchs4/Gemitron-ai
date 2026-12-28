package com.nemetron.ai

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.*
import java.io.IOException
import java.util.concurrent.TimeUnit

class AiClient(private val store: SecureStore) {
    private val http = OkHttpClient.Builder().readTimeout(90, TimeUnit.SECONDS).build()
    private val base = "https://generativelanguage.googleapis.com/v1beta"
    val defaultModel = "gemini-3.6-flash"

    private fun request(url: String): Request.Builder {
        val key = store.getGeminiKey() ?: throw IOException("Добавьте Gemini API Key в приложении на телефоне")
        return Request.Builder().url(url).header("x-goog-api-key", key)
    }

    private fun check(response: Response) {
        if (!response.isSuccessful) throw IOException(when (response.code) {
            401, 403 -> "Gemini отклонил API-ключ"
            404 -> "Gemini 3.6 Flash недоступна для этого API-ключа"
            429 -> "Достигнут лимит запросов Gemini"
            else -> "Ошибка Gemini API: ${response.code}"
        })
    }

    fun test() {
        val req = request("$base/models?pageSize=100").build()
        http.newCall(req).execute().use { response ->
            check(response)
            val models = JSONObject(response.body!!.string()).getJSONArray("models")
            val available = (0 until models.length()).map { models.getJSONObject(it) }
                .any { it.optString("name") == "models/$defaultModel" &&
                    it.optString("supportedGenerationMethods").contains("generateContent") }
            if (!available) throw IOException("Ключ работает, но Gemini 3.6 Flash не найдена в доступных моделях")
        }
    }

    fun stream(messages: JSONArray, onText: (String) -> Unit) {
        val body = JSONObject().put("contents", JSONArray((0 until messages.length()).map { i ->
            val item = messages.getJSONObject(i)
            JSONObject()
                .put("role", if (item.getString("role") == "user") "user" else "model")
                .put("parts", JSONArray().put(JSONObject().put("text", item.getString("text"))))
        }))
        val req = request("$base/models/$defaultModel:streamGenerateContent?alt=sse")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { response ->
            check(response)
            val source = response.body!!.source()
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.substring(5).trim()
                if (data == "[DONE]") break
                val obj = JSONObject(data)
                if (obj.has("error")) throw IOException("Gemini прервала ответ")
                val parts = obj.optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")
                parts?.let { arr ->
                    (0 until arr.length()).map { arr.getJSONObject(it) }
                        .filter { !it.optBoolean("thought") }
                        .forEach { part ->
                            val chunk = part.optString("text")
                            if (chunk.isNotEmpty()) onText(chunk)
                        }
                }
            }
        }
    }
}
