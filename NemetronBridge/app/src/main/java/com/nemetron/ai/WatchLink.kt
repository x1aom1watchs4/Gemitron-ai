package com.nemetron.ai

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.xiaomi.xms.wearable.Wearable
import com.xiaomi.xms.wearable.auth.Permission
import com.xiaomi.xms.wearable.message.OnMessageReceivedListener
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

class WatchLink(context: Context, private val ai: AiClient, private val status: (String) -> Unit) {
    private val appContext = context.applicationContext
    private val nodes = Wearable.getNodeApi(appContext)
    private val auth = Wearable.getAuthApi(appContext)
    private val messages = Wearable.getMessageApi(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handler = Handler(Looper.getMainLooper())
    private var nodeId: String? = null
    private var reconnectEnabled = false
    private var connecting = false
    private var answerJob: Job? = null
    private var pendingPingId: Long? = null
    private val pingTimeout = Runnable {
        if (pendingPingId != null) {
            pendingPingId = null
            status("Часы подключены, но не ответили на проверочный ping. Канал сообщений не подтверждён.")
        }
    }

    private val retry = object : Runnable {
        override fun run() { if (reconnectEnabled && nodeId == null && !connecting) findWatch() }
    }
    private val listener = OnMessageReceivedListener { fromNode, bytes ->
        runCatching {
            var message = JSONObject(String(bytes, Charsets.UTF_8))
            // Some SDK builds wrap the interconnect payload in a "data" field.
            repeat(2) {
                val nested = message.opt("data")
                if (nested is JSONObject) message = nested
                else if (nested is String && nested.trim().startsWith("{")) message = JSONObject(nested)
            }
            message
        }.onSuccess { message ->
            status("Получено сообщение от часов: ${message.optString("t", "unknown")}")
            handle(message)
        }.onFailure {
            status("Ошибка чтения сообщения от часов: ${it.message ?: "неизвестный формат"}")
        }
    }

    fun connect() {
        reconnectEnabled = true
        handler.removeCallbacks(retry)
        findWatch()
    }
    fun disconnect() {
        reconnectEnabled = false
        handler.removeCallbacks(retry)
        nodeId?.let { messages.removeListener(it) }
        nodeId = null
        status("Отключено")
    }
    private fun scheduleRetry() { if (reconnectEnabled) handler.postDelayed(retry, 5000) }

    private fun findWatch() {
        if (connecting || nodeId != null) return
        connecting = true
        nodes.connectedNodes.addOnSuccessListener { list ->
            val id = list.firstOrNull()?.id
            if (id == null) {
                connecting = false
                status("Часы не найдены. Повторим поиск через 5 секунд")
                scheduleRetry()
                return@addOnSuccessListener
            }
            auth.requestPermission(id, Permission.DEVICE_MANAGER).addOnSuccessListener {
                messages.addListener(id, listener).addOnSuccessListener {
                    nodeId = id
                    connecting = false
                    status("Часы подключены — интернет идёт через телефон")
                    sendTheme()
                }.addOnFailureListener {
                    connecting = false
                    status("Ошибка канала Xiaomi: ${it.message ?: "нет доступа"}")
                    scheduleRetry()
                }
            }.addOnFailureListener {
                connecting = false
                status("Разрешение Xiaomi не получено: ${it.message ?: "отказ"}")
                scheduleRetry()
            }
        }.addOnFailureListener {
            connecting = false
            status("Mi Fitness / Xiaomi SDK: ${it.message ?: "часы недоступны"}")
            scheduleRetry()
        }
    }

    fun send(message: JSONObject) {
        val id = nodeId
        if (id == null) { status("Сначала подключите часы через Mi Fitness"); return }
        messages.sendMessage(id, message.toString().toByteArray(Charsets.UTF_8))
            .addOnFailureListener { status("Не удалось отправить ${message.optString("t")}: ${it.message ?: "ошибка канала"}") }
    }

    fun ping() {
        val id = nodeId
        if (id == null) { status("Сначала подключите часы через Mi Fitness"); return }
        val pingId = System.currentTimeMillis()
        pendingPingId = pingId
        handler.removeCallbacks(pingTimeout)
        status("Проверяю двустороннюю связь с часами…")
        send(JSONObject().put("t", "ping").put("id", pingId))
        handler.postDelayed(pingTimeout, 5000)
    }

    private fun sendTheme() {
        if (android.os.Build.VERSION.SDK_INT < 31) return
        val scheme = dynamicDarkColorScheme(appContext)
        fun hex(color: Color) = "#%06X".format(color.toArgb() and 0xFFFFFF)
        val palette = JSONObject()
            .put("surface", hex(scheme.surface)).put("onSurface", hex(scheme.onSurface))
            .put("primary", hex(scheme.primary)).put("primaryContainer", hex(scheme.primaryContainer))
            .put("onPrimaryContainer", hex(scheme.onPrimaryContainer))
            .put("secondaryContainer", hex(scheme.secondaryContainer))
        send(JSONObject().put("t", "theme").put("c", palette))
    }

    private fun handle(message: JSONObject) {
        when (message.optString("t")) {
            "ping" -> send(JSONObject().put("t", "pong").put("id", message.optLong("id")).put("s", "Nemetron Bridge online"))
            "pong" -> {
                val id = message.optLong("id", -1L)
                if (pendingPingId == null || id == pendingPingId) {
                    pendingPingId = null
                    handler.removeCallbacks(pingTimeout)
                    status("Двусторонняя связь с часами работает")
                }
            }
            "models" -> {
                sendTheme()
                val list = JSONArray()
                    .put(JSONObject().put("p", "gemini").put("id", ai.defaultModel).put("n", "Gemini 3.6 Flash"))
                                        .put(JSONObject().put("p", "mimo").put("id", "mimo-v2.6-flash").put("n", "MiMo V2.6 Flash"))
                    .put(JSONObject().put("p", "groq").put("id", "openai/gpt-oss-20b").put("n", "Groq GPT OSS 20B"))
                send(JSONObject().put("t", "models").put("list", list))
            }
            "say" -> message.optString("s").takeIf { it.isNotBlank() }?.let { question ->
                handle(JSONObject().put("t", "ask").put("id", System.currentTimeMillis())
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("text", question))))
            }
            "ask" -> {
                val requestId = message.optLong("id", System.currentTimeMillis())
                val history = message.optJSONArray("messages") ?: JSONArray()
                status("Принят запрос от часов. Запрашиваю Gemini…")
                answerJob?.cancel()
                answerJob = scope.launch {
                    fun reply(type: String, text: String = "") {
                        send(JSONObject().put("t", type).put("id", requestId).put("s", text))
                    }
                    try {
                        if (history.length() == 0) throw IOException("Часы прислали пустой вопрос")
                        reply("generating")
                        val provider = message.optString("provider", "gemini")
                        val model = message.optString("model", ai.defaultModel)
                        status(when (provider) { "mimo" -> "Запрашиваю Xiaomi MiMo…"; "groq" -> "Запрашиваю Groq…"; else -> "Запрашиваю Gemini…" })
                        val answer = ai.generate(history, provider, model)
                        status("ИИ ответила. Передаю текст на часы…")
                        // Send short ordered-looking chunks for the watch typewriter UI.
                        answer.chunked(48).forEach { chunk ->
                            ensureActive()
                            reply("delta", chunk)
                            delay(90)
                        }
                        reply("done")
                        status("Ответ ИИ передан на часы")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        val reason = error.message ?: "Не удалось получить ответ ИИ"
                        reply("err", reason)
                        status("Ошибка ИИ: $reason")
                    }
                }
            }
        }
    }
}
