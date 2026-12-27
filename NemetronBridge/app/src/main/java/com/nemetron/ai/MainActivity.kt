package com.nemetron.ai
import android.os.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlin.concurrent.thread
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private var status by mutableStateOf("Не подключено")
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val store = SecureStore(applicationContext)
        val ai = AiClient(store)
        val link = WatchLink(applicationContext, ai) { runOnUiThread { status = it } }
        setContent {
            val colors = if (Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(this) else darkColorScheme()
            MaterialTheme(colors) { Surface(Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(12.dp)) {
                    Text("Nemetron Bridge", style = MaterialTheme.typography.headlineMedium)
                    Text(status)
                    Button({ link.connect() }) { Text("Подключить часы") }
                    listOf("gemini", "openrouter").forEach { p ->
                        var key by remember { mutableStateOf("") }
                        OutlinedTextField(key, { key = it }, label = { Text("API Key $p") }, visualTransformation = PasswordVisualTransformation())
                        Button({ thread {
                            val result = runCatching { if (key.isNotBlank()) store.put(p, key); ai.test(p) }
                            runOnUiThread { status = result.fold({ "$p: работает" }, { "$p: ${it.message}" }) }
                        } }) { Text("Сохранить и проверить") }
                    }
                    var question by remember { mutableStateOf("") }
                    OutlinedTextField(question, { question = it }, label = { Text("Вопрос (можно диктовать с клавиатуры)") })
                    Button({ link.send(JSONObject().put("t", "say").put("s", question)); question = "" }) { Text("Отправить на часы") }
                }
            } }
        }
    }
}
