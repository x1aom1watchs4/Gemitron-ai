package com.nemetron.ai

import android.os.Bundle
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private val bridgeStatus = mutableStateOf("Не подключено")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = SecureStore(applicationContext)
        val ai = AiClient(store)
        val watch = WatchLink(applicationContext, ai) { message ->
            runOnUiThread { bridgeStatus.value = message }
        }

        setContent {
            val scope = rememberCoroutineScope()
            val connectionText by bridgeStatus
            var geminiKey by remember { mutableStateOf("") }
            var keyStatus by remember { mutableStateOf(if (store.hasGeminiKey()) "Gemini API Key сохранён на этом телефоне" else "Добавьте Gemini API Key") }
            var prompt by remember { mutableStateOf("") }
            var answer by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            var connectionBusy by remember { mutableStateOf(false) }

            MaterialTheme(colorScheme = if (android.os.Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(this) else darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text("Nemetron Bridge", style = MaterialTheme.typography.headlineMedium)
                        Text("Телефон использует своё интернет-соединение и передаёт потоковый ответ Gemini на часы.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Card {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Связь с Xiaomi Watch", style = MaterialTheme.typography.titleLarge)
                                Text(connectionText)
                                Button(enabled = !connectionBusy, onClick = {
                                    connectionBusy = true
                                    watch.connect()
                                    scope.launch { kotlinx.coroutines.delay(1800); connectionBusy = false }
                                }, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (connectionBusy) "Подключение…" else "Подключить часы")
                                }
                                OutlinedButton(onClick = { watch.send(JSONObject().put("t", "ping")) },
                                    modifier = Modifier.fillMaxWidth()) { Text("Проверить связь") }
                            }
                        }
                        Card {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Модель", style = MaterialTheme.typography.titleLarge)
                                Text("Gemini 3.6 Flash", style = MaterialTheme.typography.headlineSmall)
                                Text("Одна фиксированная модель. OpenRouter убран.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                OutlinedTextField(value = geminiKey, onValueChange = { geminiKey = it },
                                    label = { Text("Gemini API Key") },
                                    visualTransformation = PasswordVisualTransformation(), singleLine = true,
                                    modifier = Modifier.fillMaxWidth())
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(enabled = geminiKey.isNotBlank(), onClick = {
                                        scope.launch {
                                            runCatching { withContext(Dispatchers.IO) { store.putGeminiKey(geminiKey) } }
                                                .onSuccess { keyStatus = "Gemini ключ сохранён с шифрованием Android Keystore" }
                                                .onFailure { keyStatus = it.message ?: "Не удалось сохранить ключ" }
                                        }
                                    }, modifier = Modifier.weight(1f)) { Text("Сохранить") }
                                    OutlinedButton(onClick = {
                                        scope.launch {
                                            keyStatus = "Проверяем Gemini 3.6 Flash…"
                                            runCatching {
                                                withContext(Dispatchers.IO) {
                                                    if (geminiKey.isNotBlank()) store.putGeminiKey(geminiKey)
                                                    ai.test()
                                                }
                                            }.onSuccess { keyStatus = "Ключ принят — Gemini 3.6 Flash доступна" }
                                                .onFailure { keyStatus = it.message ?: "Ошибка Gemini" }
                                        }
                                    }, modifier = Modifier.weight(1f)) { Text("Проверить") }
                                }
                                Text(keyStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                HorizontalDivider()
                                Text("Gemini 1.0", style = MaterialTheme.typography.titleMedium)
                                Text("Пасхалка из старой эпохи Gemini. Эта версия API уже отключена, поэтому она не будет отправлять реальные запросы.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Card {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Проверка ответа", style = MaterialTheme.typography.titleLarge)
                                OutlinedTextField(value = prompt, onValueChange = { prompt = it },
                                    label = { Text("Тестовый запрос") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                                Button(enabled = !busy && prompt.isNotBlank() && store.hasGeminiKey(), onClick = {
                                    val question = prompt.trim()
                                    busy = true
                                    answer = ""
                                    scope.launch {
                                        try {
                                            val history = JSONArray().put(JSONObject().put("role", "user").put("text", question))
                                            withContext(Dispatchers.IO) {
                                                ai.stream(history) { chunk -> scope.launch { answer += chunk } }
                                            }
                                        } catch (e: Exception) {
                                            answer = "Ошибка: ${e.message ?: "запрос не выполнен"}"
                                        } finally { busy = false }
                                    }
                                }, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (busy) "Получаем ответ…" else "Отправить запрос")
                                }
                                if (answer.isNotBlank()) Text(answer, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                        Text("API-ключ хранится только на телефоне в зашифрованном виде. Часы получают запрос и поток ответа, но не сам ключ.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
