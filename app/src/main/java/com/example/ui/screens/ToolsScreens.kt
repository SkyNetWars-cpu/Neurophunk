package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.ThemeMode
import com.example.data.db.SystemPromptEntity
import com.example.ui.components.CodeBlockBox
import com.example.ui.components.MetricTile
import com.example.ui.components.StatusPill
import com.example.ui.components.WorkstationCard
import com.example.ui.theme.AmberSecondary
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.OperationsViewModel
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PromptManagerScreen(
    opsViewModel: OperationsViewModel,
    mainViewModel: MainViewModel,
    onBack: () -> Unit,
) {
    val prompts by opsViewModel.prompts.collectAsStateWithLifecycle()
    val settings by mainViewModel.settings.collectAsStateWithLifecycle()
    var mergedPreview by remember { mutableStateOf("") }
    var editingPrompt by remember { mutableStateOf<SystemPromptEntity?>(null) }

    LaunchedEffect(prompts, settings.activeProfileId) {
        mergedPreview = opsViewModel.getMergedPromptPreview(settings.activeProfileId)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад") } },
                title = { Text("Системные промпты", style = MaterialTheme.typography.titleLarge) },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    editingPrompt = SystemPromptEntity(
                        id = "prm_${UUID.randomUUID().toString().take(8)}",
                        title = "Новый промпт",
                        level = "task",
                        content = "",
                        priority = 50,
                    )
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) { Icon(Icons.Default.Add, contentDescription = "Добавить промпт") }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                WorkstationCard {
                    Column {
                        Text("Итоговый объединённый промпт", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(6.dp))
                        CodeBlockBox(mergedPreview.take(2400).ifBlank { "(Пусто)" })
                    }
                }
            }
            items(prompts, key = { it.id }) { p ->
                WorkstationCard(modifier = Modifier.clickable { editingPrompt = p }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                StatusPill(p.level.uppercase(), MaterialTheme.colorScheme.primary, dot = false)
                                Text("v${p.version} • p${p.priority}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(p.title, style = MaterialTheme.typography.titleSmall)
                            Text(p.content, style = MaterialTheme.typography.bodySmall, maxLines = 2, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = p.isEnabled, onCheckedChange = { opsViewModel.togglePrompt(p) })
                    }
                }
            }
        }
    }

    editingPrompt?.let { p ->
        var title by remember(p.id) { mutableStateOf(p.title) }
        var level by remember(p.id) { mutableStateOf(p.level) }
        var content by remember(p.id) { mutableStateOf(p.content) }
        var priority by remember(p.id) { mutableIntStateOf(p.priority) }
        AlertDialog(
            onDismissRequest = { editingPrompt = null },
            title = { Text("Редактор промпта") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("global", "project", "persona", "task", "tool").forEach { lv ->
                            FilterChip(selected = level == lv, onClick = { level = lv }, label = { Text(lv) })
                        }
                    }
                    Text("Приоритет: $priority", style = MaterialTheme.typography.labelSmall)
                    Slider(value = priority.toFloat(), onValueChange = { priority = it.toInt() }, valueRange = 10f..100f)
                    OutlinedTextField(value = content, onValueChange = { content = it }, label = { Text("Текст инструкции") }, minLines = 4, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    opsViewModel.savePrompt(p.copy(title = title, level = level, content = content, priority = priority))
                    editingPrompt = null
                }) { Text("Сохранить") }
            },
            dismissButton = {
                Row {
                    if (!p.isBuiltIn) {
                        TextButton(onClick = {
                            opsViewModel.deletePrompt(p.id)
                            editingPrompt = null
                        }) { Text("Удалить", color = CoralError) }
                    }
                    TextButton(onClick = { editingPrompt = null }) { Text("Отмена") }
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkillsScreen(
    opsViewModel: OperationsViewModel,
    onBack: () -> Unit,
) {
    val skills by opsViewModel.skills.collectAsStateWithLifecycle()
    var showAdd by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад") } },
                title = { Text("Навыки (Skills)", style = MaterialTheme.typography.titleLarge) },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAdd = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) { Icon(Icons.Default.Add, contentDescription = "Добавить навык") }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(skills, key = { it.id }) { s ->
                WorkstationCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${s.name} v${s.version}", style = MaterialTheme.typography.titleSmall)
                            Text(s.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (s.toolsCsv.isNotBlank()) {
                                Text("Инструменты: ${s.toolsCsv}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                            }
                        }
                        if (!s.isBuiltIn) {
                            IconButton(onClick = { opsViewModel.deleteSkill(s.id) }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Удалить", tint = CoralError)
                            }
                        }
                        Switch(checked = s.isEnabled, onCheckedChange = { opsViewModel.toggleSkill(s) })
                    }
                }
            }
        }
    }

    if (showAdd) {
        var name by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("") }
        var inst by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("Новый навык") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Описание") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = inst, onValueChange = { inst = it }, label = { Text("Системные инструкции") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    opsViewModel.addSkill(name, desc, inst)
                    showAdd = false
                }) { Text("Установить") }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text("Отмена") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompanionScreen(
    mainViewModel: MainViewModel,
    onBack: () -> Unit,
) {
    val state by mainViewModel.companionState.collectAsStateWithLifecycle()
    val roles = listOf("Исследователь", "Критик", "Программист", "Архитектор", "Тестировщик", "Аналитик")
    var topic by remember { mutableStateOf("") }
    var roleA by remember { mutableStateOf("Исследователь") }
    var roleB by remember { mutableStateOf("Критик") }
    var maxTurns by remember { mutableIntStateOf(6) }
    var userNote by remember { mutableStateOf("") }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад") } },
                title = { Text("Virtual Companion (AI vs AI)", style = MaterialTheme.typography.titleLarge) },
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                WorkstationCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Примечание: диалог двух ролей одной модели не является независимой экспертной проверкой. Включена защита от зацикливания (лимит реплик, токенов, повторов и времени).",
                            style = MaterialTheme.typography.bodySmall,
                            color = AmberSecondary,
                        )
                        OutlinedTextField(value = topic, onValueChange = { topic = it }, label = { Text("Тема обсуждения") }, modifier = Modifier.fillMaxWidth())
                        Text("Роль A: $roleA", style = MaterialTheme.typography.labelSmall)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            roles.forEach { r -> FilterChip(selected = roleA == r, onClick = { roleA = r }, label = { Text(r) }) }
                        }
                        Text("Роль B: $roleB", style = MaterialTheme.typography.labelSmall)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            roles.forEach { r -> FilterChip(selected = roleB == r, onClick = { roleB = r }, label = { Text(r) }) }
                        }
                        Text("Максимум реплик: $maxTurns", style = MaterialTheme.typography.labelSmall)
                        Slider(value = maxTurns.toFloat(), onValueChange = { maxTurns = it.toInt() }, valueRange = 2f..12f, steps = 9)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { mainViewModel.startCompanionDialogue(topic, roleA, roleB, maxTurns) },
                                enabled = !state.isRunning,
                                modifier = Modifier.weight(1f),
                            ) { Text("Запустить диалог") }
                            if (state.isRunning) {
                                OutlinedButton(onClick = { mainViewModel.stopCompanion() }) {
                                    Icon(Icons.Default.Stop, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text("Стоп")
                                }
                            }
                        }
                        if (state.statusNote.isNotBlank()) {
                            Text(state.statusNote, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
            items(state.turns) { turn ->
                WorkstationCard {
                    Column {
                        StatusPill(turn.speaker, if (turn.speaker == roleA) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary)
                        Spacer(Modifier.height(4.dp))
                        Text(turn.content, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (state.summary.isNotBlank()) {
                item {
                    WorkstationCard {
                        Column {
                            StatusPill("ИТОГ (сохранён в память)", EmeraldSuccess)
                            Spacer(Modifier.height(4.dp))
                            Text(state.summary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = userNote, onValueChange = { userNote = it }, label = { Text("Вмешаться в дискуссию") }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(onClick = { mainViewModel.saveCompanionIntervention(userNote); userNote = "" }) { Text("Добавить") }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResourceMonitorScreen(
    opsViewModel: OperationsViewModel,
    mainViewModel: MainViewModel,
    onBack: () -> Unit,
) {
    val telemetry by opsViewModel.telemetry.collectAsStateWithLifecycle()
    val runtime by mainViewModel.runtimeState.collectAsStateWithLifecycle()
    val research by opsViewModel.researchRunState.collectAsStateWithLifecycle()
    val benchmarks by opsViewModel.benchmarks.collectAsStateWithLifecycle()
    val benchmarkRunning by opsViewModel.benchmarkRunning.collectAsStateWithLifecycle()
    val benchmarkStatus by opsViewModel.benchmarkStatus.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад") } },
                title = { Text("Монитор ресурсов", style = MaterialTheme.typography.titleLarge) },
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        title = "RAM занято",
                        value = opsViewModel.formatBytes(telemetry.usedRamBytes),
                        subtitle = "из ${opsViewModel.formatBytes(telemetry.totalRamBytes)}",
                        accentColor = if (telemetry.ramUsageFraction > 0.8f) CoralError else MaterialTheme.colorScheme.primary,
                        progress = telemetry.ramUsageFraction,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        title = "Heap JVM",
                        value = opsViewModel.formatBytes(telemetry.appHeapUsedBytes),
                        subtitle = "макс ${opsViewModel.formatBytes(telemetry.appHeapMaxBytes)}",
                        progress = (telemetry.appHeapUsedBytes.toFloat() / telemetry.appHeapMaxBytes.coerceAtLeast(1)),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        title = "Хранилище",
                        value = opsViewModel.formatBytes(telemetry.availableStorageBytes),
                        subtitle = "свободно",
                        progress = telemetry.storageUsageFraction,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        title = "Температура",
                        value = telemetry.thermalStatusLabel,
                        subtitle = "${telemetry.cpuCores} ядер • ${telemetry.recommendedThreads}T",
                        accentColor = if (telemetry.thermalSeverity >= 3) CoralError else EmeraldSuccess,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            item {
                WorkstationCard {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Платформа и метрики Runtime", style = MaterialTheme.typography.titleMedium)
                        Text("Устройство / SoC: ${telemetry.socHint}", style = MaterialTheme.typography.bodySmall)
                        Text("ABI: ${telemetry.supportedAbis.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
                        Text("Статус модели: ${runtime.activeBackendLabel}", style = MaterialTheme.typography.bodySmall)
                        Text(
                            "Скорость: ${"%.1f".format(runtime.lastTokensPerSecond)} tok/s • TTFT: ${runtime.lastTtftMs} мс • Токенов: ${runtime.lastTokensCount}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "Контекст: ${runtime.loadedContextSize} • Загрузка: ${runtime.lastLoadTimeMs} мс • Выгрузка: ${runtime.lastUnloadTimeMs} мс",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "Ошибки: ${runtime.totalErrors} • Отмены генерации: ${runtime.totalCancellations}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (runtime.totalErrors > 0) AmberSecondary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text("Фоновый поиск: ${if (research.isRunning) research.statusNote else "ожидание"}", style = MaterialTheme.typography.bodySmall)
                        if (runtime.lastError.isNotBlank()) {
                            Text("Ошибка runtime: ${runtime.lastError}", style = MaterialTheme.typography.bodySmall, color = CoralError)
                        }
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { opsViewModel.unloadAndFreeMemory() }, modifier = Modifier.fillMaxWidth()) {
                            Text("Режим экономии RAM (выгрузить модель)")
                        }
                    }
                }
            }
            item {
                WorkstationCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Бенчмарк потоков (4 / 6 / 8 CPU threads)", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Замеряет загрузку, TTFT, tok/s и выгрузку на одной модели и одном промпте. Результаты сохраняются локально.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { opsViewModel.runThreadBenchmark() },
                                enabled = !benchmarkRunning,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(if (benchmarkRunning) "Выполняется…" else "Запустить 4/6/8T")
                            }
                            if (benchmarks.isNotEmpty()) {
                                OutlinedButton(onClick = { opsViewModel.clearBenchmarks() }) {
                                    Text("Очистить")
                                }
                            }
                        }
                        if (benchmarkStatus.isNotBlank()) {
                            Text(benchmarkStatus, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
            if (benchmarks.isNotEmpty()) {
                items(benchmarks, key = { it.id }) { bm ->
                    WorkstationCard {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("${bm.modelName} • ${bm.threads}T", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                StatusPill(
                                    label = if (bm.errorMessage.isNotBlank()) "Ошибка" else "${"%.1f".format(bm.tokensPerSecond)} tok/s",
                                    color = if (bm.errorMessage.isNotBlank()) CoralError else EmeraldSuccess,
                                    dot = false,
                                )
                            }
                            if (bm.errorMessage.isNotBlank()) {
                                Text(bm.errorMessage, style = MaterialTheme.typography.labelSmall, color = CoralError)
                            } else {
                                Text(
                                    "TTFT: ${bm.ttftMs} мс • Всего: ${bm.totalTimeMs} мс • Токенов: ${bm.tokensGenerated} • ctx: ${bm.contextLength}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    "Загрузка: ${bm.loadTimeMs} мс • Выгрузка: ${bm.unloadTimeMs} мс",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSettingsScreen(
    mainViewModel: MainViewModel,
    opsViewModel: OperationsViewModel,
    onBack: () -> Unit,
) {
    val settings by mainViewModel.settings.collectAsStateWithLifecycle()
    val projects by mainViewModel.projects.collectAsStateWithLifecycle()
    var newProjName by remember { mutableStateOf("") }

    val exportBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) opsViewModel.exportBackup(uri)
    }
    val importBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) opsViewModel.importBackup(uri)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад") } },
                title = { Text("Настройки и бэкап", style = MaterialTheme.typography.titleLarge) },
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                WorkstationCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Проекты (Workspaces)", style = MaterialTheme.typography.titleMedium)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            projects.forEach { p ->
                                FilterChip(
                                    selected = settings.activeProjectId == p.id,
                                    onClick = { mainViewModel.switchProject(p.id) },
                                    label = { Text(p.name) },
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(value = newProjName, onValueChange = { newProjName = it }, label = { Text("Новый проект") }, singleLine = true, modifier = Modifier.weight(1f))
                            Button(onClick = { mainViewModel.createProject(newProjName, ""); newProjName = "" }) { Text("+") }
                        }
                    }
                }
            }
            item {
                WorkstationCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Тема и интерфейс", style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ThemeMode.entries.forEach { m ->
                                FilterChip(
                                    selected = settings.themeMode == m,
                                    onClick = { mainViewModel.setThemeMode(m) },
                                    label = { Text(when (m) { ThemeMode.DARK -> "Тёмная"; ThemeMode.LIGHT -> "Светлая"; ThemeMode.SYSTEM -> "Системная" }) },
                                )
                            }
                        }
                        Text("Порог авто-сжатия контекста: ${(settings.compressionThreshold * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                        Slider(value = settings.compressionThreshold, onValueChange = { mainViewModel.setCompressionThreshold(it) }, valueRange = 0.50f..0.90f)
                        Text("Скорость TTS: ${"%.1f".format(settings.ttsSpeed)}x", style = MaterialTheme.typography.labelMedium)
                        Slider(value = settings.ttsSpeed, onValueChange = { mainViewModel.setTtsSpeed(it) }, valueRange = 0.6f..1.8f)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Авто-экономия RAM", style = MaterialTheme.typography.bodyMedium)
                            Switch(checked = settings.autoMemorySaver, onCheckedChange = { mainViewModel.setAutoMemorySaver(it) })
                        }
                    }
                }
            }
            item {
                WorkstationCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Резервное копирование (ZIP + SHA-256)", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Сохраняет чаты, долговременную память, проекты, промпты, навыки, источники и задачи работника.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { exportBackup.launch("nexus_local_backup.zip") }, modifier = Modifier.weight(1f)) {
                                Text("Экспорт ZIP")
                            }
                            OutlinedButton(onClick = { importBackup.launch(arrayOf("application/zip", "*/*")) }, modifier = Modifier.weight(1f)) {
                                Text("Импорт ZIP")
                            }
                        }
                    }
                }
            }
        }
    }
}
