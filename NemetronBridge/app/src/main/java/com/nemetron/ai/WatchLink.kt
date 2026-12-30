package com.nemetron.ai

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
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
    @Volatile private var nodeId: String? = null
    @Volatile private var reconnectEnabled = false
    private var connecting = false
    private var checkingNodes = false
    private var answerJob: Job? = null
    private data class Receipt(val id: Long, val index: Int, val ack: CompletableDeferred<Unit>)
    @Volatile private var pendingReceipt: Receipt? = null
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
    private val monitor = object : Runnable {
        override fun run() {
            if (!reconnectEnabled) return
            val id = nodeId
            if (id == null) {
                if (!connecting) findWatch()
            } else if (!checkingNodes) {
                checkingNodes = true
                nodes.connectedNodes.addOnSuccessListener { list ->
                    handler.post {
                        checkingNodes = false
                        if (reconnectEnabled && nodeId == id && list.none { it.id == id }) {
                            lostConnection(id)
                        }
                    }
                }.addOnFailureListener {
                    handler.post {
                        checkingNodes = false
                        if (reconnectEnabled && nodeId == id) lostConnection(id)
                    }
                }
            }
            handler.postDelayed(this, 20000)
        }
    }

    private fun lostConnection(id: String) {
        if (!reconnectEnabled || nodeId != id) return
        nodeId = null
        runCatching { messages.removeListener(id) }
        status("Связь прервалась. Переподключаю часы…")
        scheduleRetry()
    }
    private val listener = OnMessageReceivedListener { _, bytes ->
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
            handler.post { if (reconnectEnabled) handle(message) }
        }.onFailure {
            status("Ошибка чтения сообщения от часов: ${it.message ?: "неизвестный формат"}")
        }
    }

    fun connect() {
        reconnectEnabled = true
        handler.removeCallbacks(retry)
        handler.removeCallbacks(monitor)
        handler.post(monitor)
    }
    fun disconnect() {
        reconnectEnabled = false
        scope.cancel()
        handler.removeCallbacks(retry)
        handler.removeCallbacks(monitor)
        handler.removeCallbacks(pingTimeout)
        nodeId?.let { messages.removeListener(it) }
        nodeId = null
        status("Отключено")
    }
    private fun scheduleRetry() {
        handler.removeCallbacks(retry)
        if (reconnectEnabled) handler.postDelayed(retry, 5000)
    }

    private fun findWatch() {
        if (!reconnectEnabled || connecting || nodeId != null) return
        connecting = true
        nodes.connectedNodes.addOnSuccessListener { list ->
            if (!reconnectEnabled) { connecting = false; return@addOnSuccessListener }
            val id = list.firstOrNull()?.id
            if (id == null) {
                connecting = false
                status("Часы не найдены. Повторим поиск через 5 секунд")
                scheduleRetry()
                return@addOnSuccessListener
            }
            auth.requestPermission(id, Permission.DEVICE_MANAGER).addOnSuccessListener {
                if (!reconnectEnabled) { connecting = false; return@addOnSuccessListener }
                messages.addListener(id, listener).addOnSuccessListener {
                    if (!reconnectEnabled) { messages.removeListener(id); connecting = false; return@addOnSuccessListener }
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
            .addOnFailureListener {
                handler.post {
                    if (reconnectEnabled && nodeId == id) lostConnection(id)
                }
            }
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

    // Only one packet is in flight. A lost receipt can safely replay the same index.
    private suspend fun deliver(id: Long, text: String, error: Boolean): Boolean {
        var offset = 0
        var index = 0
        while (offset < text.length) {
            currentCoroutineContext().ensureActive()
            var end = minOf(offset + 160, text.length)
            if (end < text.length && text[end - 1].isHighSurrogate()) end--
            val packet = JSONObject().put("t", "part").put("id", id).put("i", index)
                .put("s", text.substring(offset, end)).put("last", end == text.length)
                .put("error", error)
            val receipt = Receipt(id, index, CompletableDeferred())
            pendingReceipt = receipt
            try {
                for (attempt in 1..18) {
                    if (nodeId != null) send(packet)
                    if (withTimeoutOrNull(2200L) { receipt.ack.await() } != null) break
                }
                if (!receipt.ack.isCompleted) return false
            } finally {
                if (pendingReceipt === receipt) pendingReceipt = null
            }
            offset = end
            index++
        }
        return true
    }

    private fun handle(message: JSONObject) {
        when (message.optString("t")) {
            "ack" -> {
                val receipt = pendingReceipt ?: return
                if (receipt.id == message.optLong("id", -1L) && receipt.index == message.optInt("i", -1)) {
                    receipt.ack.complete(Unit)
                }
            }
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
                    .put(JSONObject().put("p", "groq").put("id", "openai/gpt-oss-20b").put("n", "Groq GPT OSS 20B"))
                    .put(JSONObject().put("p", "deepseek").put("id", "deepseek-flash").put("n", "DeepSeek Flash"))
                send(JSONObject().put("t", "models").put("list", list))
            }
            "say" -> message.optString("s").takeIf { it.isNotBlank() }?.let { question ->
                handle(JSONObject().put("t", "ask").put("id", System.currentTimeMillis())
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("text", question))))
            }
            "ask" -> {
                val requestId = message.optLong("id", System.currentTimeMillis())
                val history = message.optJSONArray("messages") ?: JSONArray()
                val confirmed = message.optInt("protocol") == 2
                answerJob?.cancel()
                answerJob = scope.launch {
                    val power = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
                    val wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Nemetron:ActiveReply").apply { setReferenceCounted(false) }
                    wake.acquire(240000L)
                    try {
                    fun reply(type: String, text: String = "") {
                        send(JSONObject().put("t", type).put("id", requestId).put("s", text))
                    }
                    reply("generating")
                    val provider = message.optString("provider", "gemini")
                    val model = message.optString("model", ai.defaultModel)
                    status(when (provider) {
                        "groq" -> "Запрашиваю Groq…"
                        "deepseek" -> "Запрашиваю DeepSeek…"
                        else -> "Запрашиваю Gemini…"
                    })
                    var failed = false
                    val text = try {
                        if (history.length() == 0) throw IOException("Часы прислали пустой вопрос")
                        ai.generate(history, provider, model)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        failed = true
                        error.message?.takeIf { it.isNotBlank() } ?: "Не удалось получить ответ ИИ"
                    }
                    ensureActive()
                    status(if (failed) "Ошибка ИИ: $text" else "Передаю ответ на часы…")
                    if (confirmed) {
                        if (!deliver(requestId, text, failed)) {
                            status("Часы не подтвердили приём. Откройте Nemetron и проверьте связь.")
                        } else if (!failed) {
                            status("Часы подтвердили получение ответа")
                        }
                    } else if (failed) {
                        reply("err", text)
                    } else {
                        // Compatibility with the 0.3 watch client. It cannot confirm delivery.
                        text.chunked(48).forEach { chunk ->
                            ensureActive()
                            reply("delta", chunk)
                            delay(90)
                        }
                        reply("done")
                        status("Отправлено без подтверждения. Обновите Nemetron на часах.")
                    }
                    } finally {
                        if (wake.isHeld) wake.release()
                    }
                }
            }
        }
    }
}
