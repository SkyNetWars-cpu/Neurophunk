package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.db.MemoryEntity
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.StatusPill
import com.example.ui.components.WorkstationCard
import com.example.ui.theme.AmberSecondary
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.launch

private val memoryCategories = listOf(
    "all" to "Все",
    "working" to "Рабочая",
    "long_term" to "Долгосрочная",
    "episodic" to "Эпизодическая",
    "project" to "Проекты",
    "error" to "Ошибки",
    "technical" to "Техбаза",
)

private val memoryStatuses = listOf("verified", "hypothesis", "pending_review", "outdated", "rejected")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allMemories by viewModel.memories.collectAsStateWithLifecycle()
    val searchHits by viewModel.memorySearchResults.collectAsStateWithLifecycle()
    val feedbackRules by viewModel.feedbackRules.collectAsStateWithLifecycle()
    val datasetEntries by viewModel.datasetEntries.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("all") }
    var showArchived by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }

    val jsonlExporter = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/jsonl")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val content = viewModel.exportDatasetJsonl()
                context.contentResolver.openOutputStream(uri)?.use {
                    it.write(content.toByteArray(Charsets.UTF_8))
                }
                viewModel.postToast("Экспортировано примеров JSONL: ${datasetEntries.size}")
            }
        }
    }

    val displayedMemories = remember(allMemories, searchHits, selectedCategory) {
        val base = searchHits ?: allMemories
        if (selectedCategory == "all") base else base.filter { it.category == selectedCategory }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = { Text("Память и знания", style = MaterialTheme.typography.headlineSmall) },
                actions = {
                    if (selectedTab == 2) {
                        IconButton(
                            onClick = { jsonlExporter.launch("nexus_lora_dataset.jsonl") },
                            modifier = Modifier.testTag("memory_export_jsonl_button"),
                        ) {
                            Icon(Icons.Default.Download, contentDescription = "Экспорт JSONL")
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            if (selectedTab < 2) {
                FloatingActionButton(
                    onClick = {
                        if (selectedTab == 0) showAddDialog = true else showFeedbackDialog = true
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.testTag("memory_fab_add"),
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Добавить")
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            TabRow(selectedTabIndex = selectedTab, containerColor = MaterialTheme.colorScheme.background) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("FTS5 (${allMemories.size})") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Правила (${feedbackRules.size})") })
                Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("JSONL (${datasetEntries.size})") })
            }

            when (selectedTab) {
                0 -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = {
                                searchQuery = it
                                viewModel.searchMemories(it)
                            },
                            placeholder = { Text("Полнотекстовый поиск FTS5…") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("memory_search_field"),
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            FilterChip(
                                selected = showArchived,
                                onClick = {
                                    showArchived = !showArchived
                                    viewModel.toggleShowArchived(showArchived)
                                },
                                label = { Text("Архив") },
                            )
                            memoryCategories.forEach { (key, label) ->
                                FilterChip(
                                    selected = selectedCategory == key,
                                    onClick = { selectedCategory = key },
                                    label = { Text(label) },
                                )
                            }
                        }

                        if (displayedMemories.isEmpty()) {
                            EmptyStateCard(
                                icon = Icons.Default.Psychology,
                                title = "Память пока пуста",
                                subtitle = "Добавьте проверенные факты, решения или технические заметки. Архивация сохраняет данные; удаление чистит индекс FTS5.",
                            )
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                items(displayedMemories, key = { it.id }) { mem ->
                                    MemoryItemCard(
                                        mem = mem,
                                        onToggleArchive = {
                                            if (mem.isArchived) viewModel.restoreMemory(mem.id)
                                            else viewModel.archiveMemory(mem.id)
                                        },
                                        onCycleStatus = {
                                            val nextIdx = (memoryStatuses.indexOf(mem.status) + 1) % memoryStatuses.size
                                            viewModel.updateMemory(mem.copy(status = memoryStatuses[nextIdx]))
                                        },
                                        onDelete = { viewModel.deleteMemory(mem.id) },
                                    )
                                }
                            }
                        }
                    }
                }

                1 -> {
                    if (feedbackRules.isEmpty()) {
                        EmptyStateCard(
                            icon = Icons.Default.Psychology,
                            title = "Нет правил исправлений",
                            subtitle = "Когда вы исправляете модель в чате или добавляете правило вручную, система ищет противоречия в FTS5 и сохраняет тестовый пример без изменения весов.",
                        )
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(feedbackRules, key = { it.id }) { rule ->
                                WorkstationCard {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            StatusPill("ПРАВИЛО", EmeraldSuccess)
                                            IconButton(onClick = { viewModel.deleteFeedbackRule(rule.id) }) {
                                                Icon(Icons.Default.DeleteOutline, contentDescription = "Удалить", tint = CoralError)
                                            }
                                        }
                                        Text(rule.correctionRule, style = MaterialTheme.typography.bodyLarge)
                                        if (rule.originalMistake.isNotBlank()) {
                                            Spacer(Modifier.height(4.dp))
                                            Text("Было: ${rule.originalMistake}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        if (rule.contradictionNote.isNotBlank()) {
                                            Spacer(Modifier.height(4.dp))
                                            Text(rule.contradictionNote, style = MaterialTheme.typography.bodySmall, color = AmberSecondary)
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text("Тест: ${rule.testExample}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                                    }
                                }
                            }
                        }
                    }
                }

                2 -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Подготовка LoRA/QLoRA датасета", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "Дообучение на телефоне не выполняется. Экспортируйте проверенные примеры JSONL для внешнего ПК.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                OutlinedButton(onClick = { jsonlExporter.launch("nexus_lora_dataset.jsonl") }) {
                                    Text("Экспорт")
                                }
                            }
                        }
                        LazyColumn(
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(datasetEntries, key = { it.id }) { e ->
                                WorkstationCard {
                                    Column {
                                        StatusPill("${e.datasetVersion} • ${e.source}", MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.height(6.dp))
                                        Text("Q: ${e.instruction}", style = MaterialTheme.typography.bodySmall)
                                        Text("A: ${e.output}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        var content by remember { mutableStateOf("") }
        var category by remember { mutableStateOf("long_term") }
        var status by remember { mutableStateOf("verified") }
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("Запомнить факт") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = content,
                        onValueChange = { content = it },
                        label = { Text("Содержание") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth().testTag("memory_dialog_content"),
                    )
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        memoryCategories.drop(1).forEach { (k, lbl) ->
                            FilterChip(selected = category == k, onClick = { category = k }, label = { Text(lbl) })
                        }
                    }
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        memoryStatuses.forEach { st ->
                            FilterChip(selected = status == st, onClick = { status = st }, label = { Text(st) })
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.addMemory(content, category, status)
                    showAddDialog = false
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { showAddDialog = false }) { Text("Отмена") } }
        )
    }

    if (showFeedbackDialog) {
        var mistake by remember { mutableStateOf("") }
        var correction by remember { mutableStateOf("") }
        var example by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showFeedbackDialog = false },
            title = { Text("Новое правило (Feedback)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = mistake, onValueChange = { mistake = it }, label = { Text("В чём была ошибка") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = correction, onValueChange = { correction = it }, label = { Text("Правильное правило") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = example, onValueChange = { example = it }, label = { Text("Контрольный пример") }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.addFeedbackRule(mistake, correction, example)
                    showFeedbackDialog = false
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { showFeedbackDialog = false }) { Text("Отмена") } }
        )
    }
}

@Composable
private fun MemoryItemCard(
    mem: MemoryEntity,
    onToggleArchive: () -> Unit,
    onCycleStatus: () -> Unit,
    onDelete: () -> Unit,
) {
    val statusColor = when (mem.status) {
        "verified" -> EmeraldSuccess
        "hypothesis" -> MaterialTheme.colorScheme.tertiary
        "rejected" -> CoralError
        "outdated" -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> AmberSecondary
    }
    WorkstationCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusPill(mem.category.uppercase(), MaterialTheme.colorScheme.primary, dot = false)
                Surface(onClick = onCycleStatus, shape = MaterialTheme.shapes.small, color = statusColor.copy(alpha = 0.0f)) {
                    StatusPill(mem.status, statusColor)
                }
                if (mem.isArchived) StatusPill("архив", AmberSecondary, dot = false)
                Spacer(Modifier.weight(1f))
                Text("${(mem.confidence * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(6.dp))
            Text(mem.content, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "src: ${mem.source}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Row {
                    IconButton(onClick = onToggleArchive) {
                        Icon(
                            if (mem.isArchived) Icons.Default.Restore else Icons.Default.Archive,
                            contentDescription = if (mem.isArchived) "Восстановить" else "В архив",
                            tint = AmberSecondary,
                        )
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Удалить", tint = CoralError)
                    }
                }
            }
        }
    }
}
