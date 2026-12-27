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

private data class ModelOption(val provider: String, val id: String, val name: String)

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
            var provider by remember { mutableStateOf(store.getSetting("provider", "gemini")) }
            var geminiKey by remember { mutableStateOf("") }
            var routerKey by remember { mutableStateOf("") }
            var keyStatus by remember { mutableStateOf("Ключи ещё не проверены") }
            var modelItems by remember { mutableStateOf(listOf<ModelOption>()) }
            var selectedModel by remember { mutableStateOf(store.getSetting("model_gemini", "")) }
            var modelMenu by remember { mutableStateOf(false) }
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
                        Text("Телефон — защищённый шлюз между часами и ИИ API.", color = MaterialTheme.colorScheme.onSurfaceVariant)

                        Card {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Связь с Xiaomi Watch", style = MaterialTheme.typography.titleLarge)
                                Text(connectionText)
                                Button(
                                    enabled = !connectionBusy,
                                    onClick = {
                                        connectionBusy = true
                                        watch.connect()
                                        scope.launch {
                                            kotlinx.coroutines.delay(1800)
                                            connectionBusy = false
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(if (connectionBusy) "Подключение…" else "Подключить часы") }
                                OutlinedButton(
                                    onClick = { watch.send(JSONObject().put("t", "bridge_status").put("s", "Nemetron Bridge online")) },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Отправить проверочное сообщение") }
                            }
                        }

                        Card {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Настройки ИИ", style = MaterialTheme.typography.titleLarge)
                                Text("Провайдер")
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = provider == "gemini", onClick = { provider = "gemini"; selectedModel = store.getSetting("model_gemini", ""); store.putSetting("provider", "gemini") }, label = { Text("Gemini") })
                                    FilterChip(selected = provider == "openrouter", onClick = { provider = "openrouter"; selectedModel = store.getSetting("model_openrouter", ""); store.putSetting("provider", "openrouter") }, label = { Text("OpenRouter") })
                                }
                                OutlinedTextField(
                                    value = geminiKey,
                                    onValueChange = { geminiKey = it },
                                    label = { Text("Gemini API Key") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        scope.launch {
                                            runCatching { withContext(Dispatchers.IO) { store.put("gemini", geminiKey) } }
                                                .onSuccess { keyStatus = "Gemini ключ сохранён зашифрованным Android Keystore" }
                                                .onFailure { keyStatus = it.message ?: "Не удалось сохранить ключ" }
                                        }
                                    }, modifier = Modifier.weight(1f)) { Text("Сохранить") }
                                    OutlinedButton(onClick = {
                                        scope.launch {
                                            keyStatus = "Проверяем Gemini…"
                                            runCatching {
                                                withContext(Dispatchers.IO) {
                                                    if (geminiKey.isNotBlank()) store.put("gemini", geminiKey)
                                                    ai.test("gemini")
                                                    ai.models("gemini").map { ModelOption("gemini", it.getString("id"), it.getString("n")) }
                                                }
                                            }.onSuccess { models ->
                                                modelItems = models
                                                keyStatus = "Gemini: ключ принят, моделей: ${models.size}"
                                            }.onFailure { keyStatus = it.message ?: "Ошибка Gemini" }
                                        }
                                    }, modifier = Modifier.weight(1f)) { Text("Проверить") }

                                }
                                OutlinedTextField(
                                    value = routerKey,
                                    onValueChange = { routerKey = it },
                                    label = { Text("OpenRouter API Key") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        scope.launch {
                                            runCatching { withContext(Dispatchers.IO) { store.put("openrouter", routerKey) } }
                                                .onSuccess { keyStatus = "OpenRouter ключ сохранён зашифрованным Android Keystore" }
                                                .onFailure { keyStatus = it.message ?: "Не удалось сохранить ключ" }
                                        }
                                    }, modifier = Modifier.weight(1f)) { Text("Сохранить") }
                                    OutlinedButton(onClick = {
                                        scope.launch {
                                            keyStatus = "Проверяем OpenRouter…"
                                            runCatching {
                                                withContext(Dispatchers.IO) {
                                                    if (routerKey.isNotBlank()) store.put("openrouter", routerKey)
                                                    ai.test("openrouter")
                                                    ai.models("openrouter").map { ModelOption("openrouter", it.getString("id"), it.getString("n")) }
                                                }
                                            }.onSuccess { models ->
                                                modelItems = models
                                                keyStatus = "OpenRouter: ключ принят, моделей: ${models.size}"
                                            }.onFailure { keyStatus = it.message ?: "Ошибка OpenRouter" }
                                        }
                                    }, modifier = Modifier.weight(1f)) { Text("Проверить") }
                                }
                                Text(keyStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }

                        Card {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Модель по умолчанию", style = MaterialTheme.typography.titleLarge)
                                Box {
                                    OutlinedButton(onClick = { modelMenu = true }, modifier = Modifier.fillMaxWidth()) {
                                        Text(if (selectedModel.isBlank()) "Выбрать загруженную модель" else selectedModel)
                                    }
                                    DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                                        modelItems.forEach { item ->
                                            DropdownMenuItem(
                                                text = { Text("${item.provider}: ${item.name}") },
                                                onClick = { provider = item.provider; selectedModel = item.id; store.putSetting("provider", item.provider); store.putSetting(if (item.provider == "gemini") "model_gemini" else "model_openrouter", item.id); modelMenu = false }
                                            )
                                        }
                                    }
                                }
                                Text("Список моделей загружается напрямую из API после проверки ключа.", style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        Card {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Проверка ИИ", style = MaterialTheme.typography.titleLarge)
                                OutlinedTextField(
                                    value = prompt,
                                    onValueChange = { prompt = it },
                                    label = { Text("Тестовый запрос") },
                                    modifier = Modifier.fillMaxWidth(),
                                    minLines = 2
                                )
                                Button(
                                    enabled = !busy && prompt.isNotBlank() && selectedModel.isNotBlank(),
                                    onClick = {
                                        val question = prompt.trim()
                                        val selected = selectedModel
                                        val selectedProvider = provider
                                        busy = true
                                        answer = ""
                                        scope.launch {
                                            try {
                                                val history = JSONArray().put(JSONObject().put("role", "user").put("text", question))
                                                withContext(Dispatchers.IO) {
                                                    ai.stream(selectedProvider, selected, history) { chunk ->
                                                        scope.launch { answer += chunk }
                                                    }
                                                }
                                            } catch (e: Exception) {
                                                answer = "Ошибка: ${e.message ?: "запрос не выполнен"}"
                                            } finally {
                                                busy = false
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(if (busy) "Получаем ответ…" else "Отправить запрос") }
                                if (answer.isNotBlank()) Text(answer, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                        Text(
                            "API-ключи остаются на телефоне. В сообщения часам не включаются секретные ключи.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
