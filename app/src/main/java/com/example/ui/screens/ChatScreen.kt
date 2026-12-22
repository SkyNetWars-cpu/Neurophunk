package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.InferenceBackendMode
import com.example.data.db.ChatMessageEntity
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.StatusPill
import com.example.ui.theme.AmberSecondary
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: MainViewModel,
    onOpenPrompts: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeState.collectAsStateWithLifecycle()
    val speechState by viewModel.speechState.collectAsStateWithLifecycle()
    val messages by viewModel.activeMessages.collectAsStateWithLifecycle()
    val summaries by viewModel.summaries.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val prompts by viewModel.prompts.collectAsStateWithLifecycle()
    val contextUsage by viewModel.contextUsage.collectAsStateWithLifecycle()
    val streamingText by viewModel.streamingText.collectAsStateWithLifecycle()
    val routingHint by viewModel.lastRoutingHint.collectAsStateWithLifecycle()

    var inputText by rememberSaveable { mutableStateOf("") }
    var showSessionsSheet by remember { mutableStateOf(false) }
    var showProfileMenu by remember { mutableStateOf(false) }
    var showBackendMenu by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    LaunchedEffect(messages.size, streamingText.length) {
        if (messages.isNotEmpty() || streamingText.isNotEmpty()) {
            listState.animateScrollToItem((messages.size + if (streamingText.isNotEmpty()) 1 else 0).coerceAtLeast(1) - 1)
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.speech.startListening { recognized ->
                inputText = if (inputText.isBlank()) recognized else "$inputText $recognized"
            }
        } else {
            viewModel.postToast("Нет разрешения на микрофон для голосового ввода.")
        }
    }

    val personaProfiles = remember(prompts) {
        prompts.filter { it.level == "persona" }
    }
    val activeProfileTitle = personaProfiles.firstOrNull { it.profileId == settings.activeProfileId }?.title ?: "General"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
    ) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            title = {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "NexusLocal",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                        )
                        val statusColor = when {
                            runtime.isGenerating -> AmberSecondary
                            runtime.isModelLoaded -> EmeraldSuccess
                            settings.backendMode == InferenceBackendMode.EXTERNAL_SERVER -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        val statusText = when {
                            runtime.isGenerating -> "Генерация"
                            runtime.isModelLoaded -> runtime.loadedModelName.take(12)
                            settings.backendMode == InferenceBackendMode.EXTERNAL_SERVER -> "Сервер"
                            else -> "Офлайн"
                        }
                        StatusPill(
                            label = statusText,
                            color = statusColor,
                            modifier = Modifier.clickable { onOpenModels() },
                        )
                    }
                    Text(
                        text = "$activeProfileTitle • ${runtime.lastTokensPerSecond.let { if (it > 0f) "%.1f tok/s".format(it) else runtime.activeBackendLabel }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            actions = {
                IconButton(
                    onClick = { showSessionsSheet = true },
                    modifier = Modifier.testTag("chat_sessions_button"),
                ) {
                    Icon(Icons.Default.History, contentDescription = "История сессий")
                }
                IconButton(
                    onClick = { viewModel.createNewSession() },
                    modifier = Modifier.testTag("chat_new_session_button"),
                ) {
                    Icon(Icons.Default.AddComment, contentDescription = "Новая сессия")
                }
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("chat_settings_button"),
                ) {
                    Icon(Icons.Default.Tune, contentDescription = "Настройки")
                }
            },
        )

        // Compact control bar: Backend switch, Profile switch, Context fill meter
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box {
                        FilterChip(
                            selected = false,
                            onClick = { showBackendMenu = true },
                            label = {
                                Text(
                                    when (settings.backendMode) {
                                        InferenceBackendMode.AUTO -> "Авто"
                                        InferenceBackendMode.LOCAL_GGUF -> "GGUF CPU"
                                        InferenceBackendMode.EXTERNAL_SERVER -> "Сервер PC"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                            modifier = Modifier.testTag("chat_backend_chip"),
                        )
                        DropdownMenu(expanded = showBackendMenu, onDismissRequest = { showBackendMenu = false }) {
                            InferenceBackendMode.entries.forEach { mode ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            when (mode) {
                                                InferenceBackendMode.AUTO -> "Авто (локальная или сервер)"
                                                InferenceBackendMode.LOCAL_GGUF -> "Локальная GGUF (llama.cpp)"
                                                InferenceBackendMode.EXTERNAL_SERVER -> "Внешний сервер (HTTP/SSE)"
                                            }
                                        )
                                    },
                                    onClick = {
                                        viewModel.setBackendMode(mode)
                                        showBackendMenu = false
                                    }
                                )
                            }
                        }
                    }

                    Box {
                        FilterChip(
                            selected = false,
                            onClick = { showProfileMenu = true },
                            label = {
                                Text(
                                    activeProfileTitle.take(14),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                )
                            },
                            modifier = Modifier.testTag("chat_profile_chip"),
                        )
                        DropdownMenu(expanded = showProfileMenu, onDismissRequest = { showProfileMenu = false }) {
                            personaProfiles.forEach { p ->
                                DropdownMenuItem(
                                    text = { Text(p.title) },
                                    onClick = {
                                        viewModel.setProfile(p.profileId)
                                        showProfileMenu = false
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Редактор промптов…") },
                                onClick = {
                                    showProfileMenu = false
                                    onOpenPrompts()
                                }
                            )
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    IconButton(
                        onClick = { viewModel.compressCurrentSession(auto = false) },
                        modifier = Modifier.testTag("chat_compress_button"),
                    ) {
                        Icon(
                            Icons.Default.Compress,
                            contentDescription = "Сжать контекст",
                            tint = if (contextUsage.needsCompression) AmberSecondary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    if (summaries.isNotEmpty()) {
                        IconButton(
                            onClick = { viewModel.restoreSessionArchive() },
                            modifier = Modifier.testTag("chat_restore_archive_button"),
                        ) {
                            Icon(
                                Icons.Default.Restore,
                                contentDescription = "Восстановить архив",
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                // Context fill bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "CTX ${contextUsage.totalTokens}/${contextUsage.maxContextTokens}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (contextUsage.needsCompression) AmberSecondary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LinearProgressIndicator(
                        progress = { contextUsage.fillRatio.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .weight(1f)
                            .height(4.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = when {
                            contextUsage.fillRatio >= 0.9f -> CoralError
                            contextUsage.needsCompression -> AmberSecondary
                            else -> MaterialTheme.colorScheme.primary
                        },
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                    if (summaries.isNotEmpty()) {
                        Text(
                            text = "архив: ${summaries.sumOf { it.compressedMessageCount }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
            }
        }

        AnimatedVisibility(visible = routingHint.isNotBlank()) {
            Text(
                text = "Маршрутизация: $routingHint",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Message stream
        if (messages.isEmpty() && streamingText.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                EmptyStateCard(
                    icon = Icons.Default.Terminal,
                    title = "Локальная станция готова",
                    subtitle = "Загрузите GGUF-модель во вкладке «Модели», подключите llama-server/Ollama или используйте локальные команды: «Запомни: …», «Покажи память», «Найди в памяти: …».",
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(messages, key = { it.id }) { msg ->
                    ChatBubble(
                        message = msg,
                        onSpeak = { viewModel.speech.speak(msg.content, settings.ttsSpeed) },
                        onStopSpeak = { viewModel.speech.stopSpeaking() },
                        isSpeaking = speechState.isSpeaking,
                    )
                }
                if (streamingText.isNotEmpty()) {
                    item(key = "streaming") {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "ГЕНЕРАЦИЯ…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(text = streamingText, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            }
        }

        // Quick command chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(
                "Запомни: " to "Запомни",
                "Покажи память" to "Память",
                "Найди в памяти: " to "Поиск в памяти",
                "Восстанови старый контекст" to "Вернуть архив",
            ).forEach { (cmd, label) ->
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.clickable {
                        if (cmd.endsWith(" ")) inputText = cmd else viewModel.sendMessage(cmd)
                    },
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Input bar
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = {
                        if (speechState.isListening) {
                            viewModel.speech.stopListening()
                        } else {
                            val granted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                viewModel.speech.startListening { recognized ->
                                    inputText = if (inputText.isBlank()) recognized else "$inputText $recognized"
                                }
                            } else {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    },
                    modifier = Modifier.testTag("chat_voice_button"),
                ) {
                    Icon(
                        imageVector = if (speechState.isListening) Icons.Default.MicOff else Icons.Default.Mic,
                        contentDescription = "Голосовой ввод",
                        tint = if (speechState.isListening) CoralError else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = { Text("Сообщение или команда…", style = MaterialTheme.typography.bodyMedium) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_input_field"),
                    maxLines = 4,
                    shape = MaterialTheme.shapes.large,
                )

                if (runtime.isGenerating) {
                    IconButton(
                        onClick = { viewModel.stopGeneration() },
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.errorContainer)
                            .testTag("chat_stop_button"),
                    ) {
                        Icon(
                            Icons.Default.Stop,
                            contentDescription = "Остановить генерацию",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                } else {
                    IconButton(
                        onClick = {
                            val toSend = inputText
                            inputText = ""
                            viewModel.sendMessage(toSend)
                        },
                        enabled = inputText.isNotBlank(),
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(
                                if (inputText.isNotBlank()) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceContainerHighest
                            )
                            .testTag("chat_send_button"),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Отправить",
                            tint = if (inputText.isNotBlank()) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    if (showSessionsSheet) {
        ModalBottomSheet(onDismissRequest = { showSessionsSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("История сессий", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = {
                        viewModel.createNewSession()
                        showSessionsSheet = false
                    }) {
                        Text("+ Новая")
                    }
                }
                Spacer(Modifier.height(8.dp))
                sessions.forEach { sess ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clickable {
                                viewModel.selectSession(sess.id)
                                showSessionsSheet = false
                            },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = sess.title,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            IconButton(onClick = { viewModel.deleteSession(sess.id) }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Удалить сессию", tint = CoralError)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ChatBubble(
    message: ChatMessageEntity,
    onSpeak: () -> Unit,
    onStopSpeak: () -> Unit,
    isSpeaking: Boolean,
) {
    val isUser = message.role == "user"
    val isTool = message.role == "tool"
    val isSystem = message.role == "system"

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 330.dp),
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isUser) 16.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 16.dp,
            ),
            color = when {
                isUser -> MaterialTheme.colorScheme.primaryContainer
                isTool -> MaterialTheme.colorScheme.surfaceContainerLowest
                isSystem -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                else -> MaterialTheme.colorScheme.surface
            },
            border = BorderStroke(
                1.dp,
                when {
                    isUser -> MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                    isTool -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f)
                    isSystem -> AmberSecondary.copy(alpha = 0.4f)
                    else -> MaterialTheme.colorScheme.outline
                }
            ),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = when {
                            isUser -> "ВЫ"
                            isTool -> message.modelLabel.ifBlank { "ИНСТРУМЕНТ" }.uppercase()
                            isSystem -> "RUNTIME"
                            else -> message.modelLabel.ifBlank { "АССИСТЕНТ" }.uppercase()
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            isUser -> MaterialTheme.colorScheme.primary
                            isTool -> MaterialTheme.colorScheme.tertiary
                            isSystem -> AmberSecondary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    if (!isUser && message.tokensPerSecond > 0f) {
                        Text(
                            text = "%.1f tok/s".format(message.tokensPerSecond),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = message.content,
                    style = if (isTool) MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily)
                    else MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (message.role == "assistant") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        IconButton(onClick = { if (isSpeaking) onStopSpeak() else onSpeak() }) {
                            Icon(
                                imageVector = if (isSpeaking) Icons.Default.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = "Озвучить",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
