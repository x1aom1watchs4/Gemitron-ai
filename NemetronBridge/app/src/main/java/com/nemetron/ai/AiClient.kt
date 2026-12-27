package com.nemetron.ai
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.*
import java.io.IOException
import java.util.concurrent.TimeUnit

class AiClient(private val store: SecureStore) {
    private val http = OkHttpClient.Builder().readTimeout(90, TimeUnit.SECONDS).build()
    private val gemini = "https://generativelanguage.googleapis.com/v1beta"
    private val router = "https://openrouter.ai/api/v1"

    private fun request(p: String, url: String): Request.Builder {
        val key = store.get(p) ?: throw IOException("Нет ключа $p")
        val b = Request.Builder().url(url)
        return if (p == "gemini") b.header("x-goog-api-key", key) else b.header("Authorization", "Bearer $key")
    }
    private fun check(r: Response) {
        if (!r.isSuccessful) throw IOException(when (r.code) {
            401, 403 -> "Ключ отклонён"; 402 -> "Недостаточно кредитов"
            404 -> "Модель недоступна"; 429 -> "Лимит запросов"; else -> "Ошибка API ${r.code}" })
    }
    private fun json(p: String, url: String) = http.newCall(request(p, url).build()).execute().use { check(it); JSONObject(it.body!!.string()) }
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    fun test(p: String) { if (p == "gemini") json(p, "$gemini/models") else json(p, "$router/key") }

    fun models(p: String): List<JSONObject> {
        fun item(id: String, n: String) = JSONObject().put("p", p).put("id", id).put("n", n.take(28))
        return if (p == "gemini") json(p, "$gemini/models?pageSize=100").getJSONArray("models").objects()
            .filter { "generateContent" in it.optString("supportedGenerationMethods") && it.getString("name").startsWith("models/gemini") }
            .map { item(it.getString("name").removePrefix("models/"), it.optString("displayName")) }
        else json(p, "$router/models").getJSONArray("data").objects()
            .sortedByDescending { "nemotron" in it.getString("id") }
            .map { item(it.getString("id"), it.getString("name")) }
    }

    fun stream(p: String, model: String, messages: JSONArray, onText: (String) -> Unit) {
        val body: JSONObject
        val url: String
        if (p == "gemini") {
            url = "$gemini/models/$model:streamGenerateContent?alt=sse"
            body = JSONObject().put("contents", JSONArray(messages.objects().map {
                JSONObject().put("role", if (it.getString("role") == "user") "user" else "model")
                    .put("parts", JSONArray().put(JSONObject().put("text", it.getString("text")))) }))
        } else {
            url = "$router/chat/completions"
            body = JSONObject().put("model", model).put("stream", true).put("messages", JSONArray(messages.objects().map {
                JSONObject().put("role", it.getString("role")).put("content", it.getString("text")) }))
        }
        val req = request(p, url).post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { r ->
            check(r)
            val src = r.body!!.source()
            while (true) {
                val line = src.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.substring(5).trim()
                if (data == "[DONE]") break
                val o = JSONObject(data)
                if (o.has("error")) throw IOException("Провайдер прервал ответ")
                if (p == "gemini") {
                    val parts = o.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                    parts?.let { arr -> (0 until arr.length()).map { arr.getJSONObject(it) }.filter { !it.optBoolean("thought") }.forEach { onText(it.optString("text")) } }
                } else {
                    val d = o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
                    if (d != null && !d.isNull("content")) onText(d.getString("content"))
                }
            }
        }
    }
}
