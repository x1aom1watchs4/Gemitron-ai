package com.nemetron.ai
import android.content.Context
import com.xiaomi.xms.wearable.Wearable
import com.xiaomi.xms.wearable.auth.Permission
import com.xiaomi.xms.wearable.message.OnMessageReceivedListener
import kotlinx.coroutines.*
import org.json.*

class WatchLink(context: Context, private val ai: AiClient, private val status: (String) -> Unit) {
    private val nodes = Wearable.getNodeApi(context)
    private val auth = Wearable.getAuthApi(context)
    private val messages = Wearable.getMessageApi(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var node: String? = null
    private var job: Job? = null
    private val listener = OnMessageReceivedListener { _, bytes -> handle(JSONObject(String(bytes))) }

    fun connect() {
        nodes.connectedNodes.addOnSuccessListener { list ->
            val id = list.firstOrNull()?.id ?: return@addOnSuccessListener status("Часы не найдены")
            auth.requestPermission(id, Permission.DEVICE_MANAGER).addOnSuccessListener {
                node?.let { old -> messages.removeListener(old) }
                node = id
                messages.addListener(id, listener)
                    .addOnSuccessListener { status("Часы подключены") }
                    .addOnFailureListener { status("Канал: ${it.message}") }
            }.addOnFailureListener { status("Нет разрешения: ${it.message}") }
        }.addOnFailureListener { status("Mi Fitness: ${it.message}") }
    }
    fun send(o: JSONObject) {
        val id = node ?: return status("Сначала подключите часы")
        messages.sendMessage(id, o.toString().toByteArray()).addOnFailureListener { status("Не отправлено: ${it.message}") }
    }
    private fun handle(m: JSONObject) {
        if (m.getString("t") == "models") scope.launch {
            val all = listOf("gemini", "openrouter").flatMap { p -> runCatching { ai.models(p).take(10) }.getOrDefault(emptyList()) }
            send(JSONObject().put("t", "models").put("list", JSONArray(all)))
        } else if (m.getString("t") == "ask") {
            job?.cancel()
            job = scope.launch {
                val id = m.getLong("id")
                fun reply(t: String, s: String = "") = send(JSONObject().put("t", t).put("id", id).put("s", s))
                val buffer = StringBuilder()
                var last = 0L
                try {
                    ai.stream(m.getString("provider"), m.getString("model"), m.getJSONArray("messages")) {
                        ensureActive()
                        buffer.append(it)
                        if (System.currentTimeMillis() - last > 500) {
                            reply("delta", buffer.toString()); buffer.clear(); last = System.currentTimeMillis()
                        }
                    }
                    if (buffer.isNotEmpty()) reply("delta", buffer.toString())
                    reply("done")
                } catch (e: CancellationException) { throw e
                } catch (e: java.net.UnknownHostException) { reply("err", "Нет интернета")
                } catch (e: Exception) { reply("err", e.message ?: "Сбой запроса") }
            }
        }
    }
}
