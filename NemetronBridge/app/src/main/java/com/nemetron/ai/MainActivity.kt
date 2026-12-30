package com.nemetron.ai

import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = SecureStore(applicationContext)
        val ai = AiClient(store)
        fun startBridge() {
            if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                BridgeService.status.value = "Для фоновой связи разрешите доступ к ближайшим устройствам"
                return
            }
            runCatching { BridgeService.start(this) }.onFailure {
                BridgeService.status.value = "Не удалось запустить фоновый мост: " + (it.message ?: "ошибка Android")
            }
        }
        val backgroundPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            startBridge()
        }
        fun enableBackground() {
            val permissions = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            if (permissions.isEmpty()) startBridge() else backgroundPermissions.launch(permissions.toTypedArray())
        }
        setContent {
            val scope = rememberCoroutineScope()
            val connectionText by BridgeService.status
            val backgroundActive by BridgeService.active
            var geminiKey by remember { mutableStateOf("") }
            var groqKey by remember { mutableStateOf("") }
            var deepSeekKey by remember { mutableStateOf("") }
            var deepSeekStatus by remember { mutableStateOf(if (store.hasDeepSeekKey()) "DeepSeek API Key сохранён" else "DeepSeek ещё не настроен") }
            var deepSeekBusy by remember { mutableStateOf(false) }
            var keyStatus by remember { mutableStateOf(if (store.hasGeminiKey()) "Gemini API Key сохранён на этом телефоне" else "Добавьте Gemini API Key") }
            var groqStatus by remember { mutableStateOf(if (store.hasGroqKey()) "Groq API Key сохранён на этом телефоне" else "Groq ещё не настроен") }
            var prompt by remember { mutableStateOf("") }
            var answer by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            var connectionBusy by remember { mutableStateOf(false) }

            // Subtle press depth: preserve the existing Material colors and shapes.
            val tactileElevation = ButtonDefaults.buttonElevation(
                defaultElevation = 2.dp,
                pressedElevation = 0.dp,
                focusedElevation = 3.dp,
                hoveredElevation = 3.dp,
                disabledElevation = 0.dp
            )

            MaterialTheme(colorScheme = if (android.os.Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(this) else darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text("Nemetron Bridge", style = MaterialTheme.typography.headlineMedium)
                        Text("Телефон использует своё интернет-соединение и передаёт ответы Gemini, Groq и DeepSeek на часы.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Card {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Связь с Xiaomi Watch", style = MaterialTheme.typography.titleLarge)
                                Text(connectionText)
                                Button(elevation = tactileElevation, enabled = !connectionBusy && !backgroundActive, onClick = {
                                    connectionBusy = true
                                    enableBackground()
                                    scope.launch { kotlinx.coroutines.delay(1800); connectionBusy = false }
                                }, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (backgroundActive) "Фоновый режим включён" else if (connectionBusy) "Подключение…" else "Включить фоновый режим")
                                }
                                Text("Можно заблокировать телефон или свернуть Bridge. Bluetooth, Mi Fitness и интернет должны оставаться доступными.", style = MaterialTheme.typography.bodySmall)
                                if (backgroundActive) {
                                    OutlinedButton(onClick = { BridgeService.stop(this@MainActivity) }, modifier = Modifier.fillMaxWidth()) {
                                        Text("Остановить фоновый режим")
                                    }
                                }
                                OutlinedButton(elevation = tactileElevation, onClick = { BridgeService.ping() },
                                    modifier = Modifier.fillMaxWidth()) { Text("Проверить связь") }
                            }
                        }
                        Card {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Модель", style = MaterialTheme.typography.titleLarge)
                                Text("Gemini 3.6 Flash", style = MaterialTheme.typography.headlineSmall)
                                Text("Gemini, Groq и DeepSeek. Выбор модели — нажатием на название модели на часах.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                OutlinedTextField(value = geminiKey, onValueChange = { geminiKey = it },
                                    label = { Text("Gemini API Key") },
                                    visualTransformation = PasswordVisualTransformation(), singleLine = true,
                                    modifier = Modifier.fillMaxWidth())
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(elevation = tactileElevation, enabled = geminiKey.isNotBlank(), onClick = {
                                        scope.launch {
                                            runCatching { withContext(Dispatchers.IO) { store.putGeminiKey(geminiKey) } }
                                                .onSuccess { keyStatus = "Gemini ключ сохранён с шифрованием Android Keystore" }
                                                .onFailure { keyStatus = it.message ?: "Не удалось сохранить ключ" }
                                        }
                                    }, modifier = Modifier.weight(1f)) { Text("Сохранить") }
                                    OutlinedButton(elevation = tactileElevation, onClick = {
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
                                HorizontalDivider()
                                Text("Groq — GPT OSS 20B", style = MaterialTheme.typography.titleMedium)
                                OutlinedTextField(value = groqKey, onValueChange = { groqKey = it },
                                    label = { Text("Groq API Key") }, visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true, modifier = Modifier.fillMaxWidth())
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(elevation = tactileElevation, enabled = groqKey.isNotBlank(), onClick = {
                                        scope.launch {
                                            runCatching { withContext(Dispatchers.IO) { store.putGroqKey(groqKey) } }
                                                .onSuccess { groqStatus = "Groq ключ сохранён с шифрованием Android Keystore" }
                                                .onFailure { groqStatus = it.message ?: "Не удалось сохранить Groq ключ" }
                                        }
                                    }, modifier = Modifier.weight(1f)) { Text("Сохранить Groq") }
                                    OutlinedButton(elevation = tactileElevation, onClick = {
                                        scope.launch {
                                            groqStatus = "Проверяем Groq GPT OSS 20B…"
                                            runCatching {
                                                withContext(Dispatchers.IO) {
                                                    if (groqKey.isNotBlank()) store.putGroqKey(groqKey)
                                                    ai.testGroq()
                                                }
                                            }.onSuccess { groqStatus = "Groq отвечает — ключ работает" }
                                                .onFailure { groqStatus = it.message ?: "Ошибка Groq" }
                                        }
                                    }, modifier = Modifier.weight(1f)) { Text("Проверить") }
                                }
                                Text(groqStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                HorizontalDivider()
                                Text("DeepSeek Flash", style = MaterialTheme.typography.titleMedium)
                                Text("Платный API: запросы расходуют баланс.", style = MaterialTheme.typography.bodySmall)
                                OutlinedTextField(value = deepSeekKey, onValueChange = { deepSeekKey = it },
                                    label = { Text("DeepSeek API Key") }, visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true, modifier = Modifier.fillMaxWidth())
                                Button(elevation = tactileElevation, enabled = !deepSeekBusy && deepSeekKey.isNotBlank(), onClick = {
                                    deepSeekBusy = true
                                    scope.launch {
                                        try {
                                            val typed = deepSeekKey
                                            withContext(Dispatchers.IO) { store.putDeepSeekKey(typed) }
                                            deepSeekKey = ""
                                            deepSeekStatus = "Ключ сохранён с шифрованием Android Keystore"
                                        } catch (e: Exception) { deepSeekStatus = "Не удалось сохранить ключ" }
                                        finally { deepSeekBusy = false }
                                    }
                                }, modifier = Modifier.fillMaxWidth()) { Text("Сохранить DeepSeek") }
                                OutlinedButton(elevation = tactileElevation, enabled = !deepSeekBusy && (deepSeekKey.isNotBlank() || store.hasDeepSeekKey()), onClick = {
                                    deepSeekBusy = true
                                    scope.launch {
                                        deepSeekStatus = "Проверяем баланс…"
                                        try {
                                            val typed = deepSeekKey
                                            deepSeekStatus = withContext(Dispatchers.IO) {
                                                if (typed.isNotBlank()) store.putDeepSeekKey(typed)
                                                ai.testDeepSeek()
                                            }
                                            deepSeekKey = ""
                                        } catch (e: Exception) { deepSeekStatus = e.message ?: "Ошибка DeepSeek" }
                                        finally { deepSeekBusy = false }
                                    }
                                }, modifier = Modifier.fillMaxWidth()) { Text("Проверить ключ и баланс") }
                                Text(deepSeekStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                                Button(elevation = tactileElevation, enabled = !busy && prompt.isNotBlank() && store.hasGeminiKey(), onClick = {
                                    val question = prompt.trim()
                                    busy = true
                                    answer = ""
                                    scope.launch {
                                        try {
                                            val history = JSONArray().put(JSONObject().put("role", "user").put("text", question))
                                            answer = withContext(Dispatchers.IO) {
                                                ai.generate(history)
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
