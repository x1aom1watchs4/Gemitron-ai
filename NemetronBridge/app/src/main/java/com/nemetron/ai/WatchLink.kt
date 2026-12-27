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

class WatchLink(
    context: Context,
    private val ai: AiClient,
    private val status: (String) -> Unit
) {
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

    private val retry = object : Runnable {
        override fun run() {
            if (reconnectEnabled && nodeId == null && !connecting) findWatch()
        }
    }

    private val listener = OnMessageReceivedListener { _, bytes ->
        runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }
            .onSuccess(::handle)
            .onFailure { status("Получено некорректное сообщение от часов") }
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

    private fun scheduleRetry() {
        if (reconnectEnabled) handler.postDelayed(retry, 5000)
    }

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
            auth.requestPermission(id, Permission.DEVICE_MANAGER)
                .addOnSuccessListener {
                    messages.addListener(id, listener)
                        .addOnSuccessListener {
                            nodeId = id
                            connecting = false
                            status("Часы подключены")
                        }
                        .addOnFailureListener {
                            connecting = false
                            status("Ошибка канала Xiaomi: ${it.message ?: "нет доступа"}")
                            scheduleRetry()
                        }
                }
                .addOnFailureListener {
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
        if (id == null) {
            status("Сначала подключите часы через Mi Fitness")
            return
        }
        messages.sendMessage(id, message.toString().toByteArray(Charsets.UTF_8))
            .addOnFailureListener { status("Не удалось отправить сообщение: ${it.message ?: "ошибка канала"}") }
    }

    private fun sendTheme() {
        if (android.os.Build.VERSION.SDK_INT < 31) return
        val scheme = dynamicDarkColorScheme(appContext)
        fun hex(color: Color) = "#%06X".format(color.toArgb() and 0xFFFFFF)
        val palette = JSONObject()
            .put("surface", hex(scheme.surface))
            .put("onSurface", hex(scheme.onSurface))
            .put("primary", hex(scheme.primary))
            .put("primaryContainer", hex(scheme.primaryContainer))
            .put("onPrimaryContainer", hex(scheme.onPrimaryContainer))
            .put("secondaryContainer", hex(scheme.secondaryContainer))
        send(JSONObject().put("t", "theme").put("c", palette))
    }

    private fun handle(message: JSONObject) {
        when (message.optString("t")) {
            "ping" -> send(JSONObject().put("t", "pong").put("s", "Nemetron Bridge online"))
            "models" -> {
                sendTheme()
                scope.launch {
                val models = JSONArray()
                listOf("gemini", "openrouter").forEach { provider ->
                    runCatching { ai.models(provider).take(30) }
                        .getOrDefault(emptyList())
                        .forEach { models.put(it) }
                }
                send(JSONObject().put("t", "models").put("list", models))
                }
            }
            "ask" -> {
                answerJob?.cancel()
                answerJob = scope.launch {
                    val requestId = message.optLong("id", System.currentTimeMillis())
                    fun reply(type: String, text: String = "") {
                        send(JSONObject().put("t", type).put("id", requestId).put("s", text))
                    }
                    val buffer = StringBuilder()
                    var lastSentAt = 0L
                    try {
                        val provider = message.getString("provider")
                        val model = message.getString("model")
                        val history = message.getJSONArray("messages")
                        reply("generating")
                        ai.stream(provider, model, history) { chunk ->
                            ensureActive()
                            buffer.append(chunk)
                            val now = System.currentTimeMillis()
                            if (now - lastSentAt >= 350 && buffer.isNotEmpty()) {
                                reply("delta", buffer.toString())
                                buffer.clear()
                                lastSentAt = now
                            }
                        }
                        if (buffer.isNotEmpty()) reply("delta", buffer.toString())
                        reply("done")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        reply("err", error.message ?: "Не удалось получить ответ")
                    }
                }
            }
        }
    }
}
