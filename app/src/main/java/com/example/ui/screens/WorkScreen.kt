package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Hexagon
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TextSnippet
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.db.WorkerTaskEntity
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.StatusPill
import com.example.ui.components.WorkstationCard
import com.example.ui.theme.AmberSecondary
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.OperationsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkScreen(
    opsViewModel: OperationsViewModel,
    onOpenDocumentLab: () -> Unit,
    onOpenBinaryAnalyzer: () -> Unit,
    onOpenCompanion: () -> Unit,
    onOpenPrompts: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenResourceMonitor: () -> Unit,
    onOpenBackupSettings: () -> Unit,
) {
    val tasks by opsViewModel.workerTasks.collectAsStateWithLifecycle()
    val logs by opsViewModel.selectedWorkerLogs.collectAsStateWithLifecycle()
    val checkpoints by opsViewModel.selectedWorkerCheckpoints.collectAsStateWithLifecycle()

    var showCreateDialog by remember { mutableStateOf(false) }
    var inspectTask by remember { mutableStateOf<WorkerTaskEntity?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = { Text("Работник и инструменты", style = MaterialTheme.typography.headlineSmall) },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreateDialog = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("work_add_task_fab"),
            ) {
                Icon(Icons.Default.Add, contentDescription = "Новая задача")
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text("МОДУЛИ РАБОЧЕЙ СТАНЦИИ", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ToolShortcutTile(Icons.Default.Description, "Document Lab", onOpenDocumentLab, "tool_doc_lab")
                    ToolShortcutTile(Icons.Default.Hexagon, "Binary Analyzer", onOpenBinaryAnalyzer, "tool_binary")
                    ToolShortcutTile(Icons.Default.Forum, "AI vs AI", onOpenCompanion, "tool_companion")
                    ToolShortcutTile(Icons.Default.TextSnippet, "Промпты", onOpenPrompts, "tool_prompts")
                    ToolShortcutTile(Icons.Default.Extension, "Навыки", onOpenSkills, "tool_skills")
                    ToolShortcutTile(Icons.Default.Speed, "Ресурсы", onOpenResourceMonitor, "tool_resources")
                    ToolShortcutTile(Icons.Default.Archive, "Бэкап", onOpenBackupSettings, "tool_backup")
                }
            }

            item {
                Spacer(Modifier.height(4.dp))
                Text("ЗАДАЧИ АВТОНОМНОГО РАБОТНИКА (${tasks.size})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (tasks.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Default.Build,
                        title = "Очередь работника пуста",
                        subtitle = "Поставьте поэтапную задачу: поиск по памяти FTS5, разбор URL или подготовка отчёта. Опасные действия всегда требуют подтверждения.",
                    )
                }
            } else {
                items(tasks, key = { it.id }) { task ->
                    WorkerTaskCard(
                        task = task,
                        onOpenLogs = {
                            opsViewModel.selectWorkerTask(task.id)
                            inspectTask = task
                        },
                        onPause = { opsViewModel.pauseWorkerTask(task.id) },
                        onResume = { opsViewModel.resumeWorkerTask(task) },
                        onApprove = { opsViewModel.approveWorkerTask(task.id) },
                        onDelete = { opsViewModel.deleteWorkerTask(task.id) },
                    )
                }
            }
        }
    }

    if (showCreateDialog) {
        var title by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("Новая задача работника") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Название") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("worker_title_field"),
                    )
                    OutlinedTextField(
                        value = desc,
                        onValueChange = { desc = it },
                        label = { Text("Описание (можно добавить URL)") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth().testTag("worker_desc_field"),
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    opsViewModel.createAndRunWorkerTask(title, desc)
                    showCreateDialog = false
                }) { Text("Запустить") }
            },
            dismissButton = { TextButton(onClick = { showCreateDialog = false }) { Text("Отмена") } }
        )
    }

    inspectTask?.let { task ->
        ModalBottomSheet(onDismissRequest = { inspectTask = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text("Журнал и чекпоинты: ${task.title}", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                if (task.resultSummary.isNotBlank()) {
                    Text(task.resultSummary, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                }
                LazyColumn(modifier = Modifier.height(340.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (checkpoints.isNotEmpty()) {
                        item {
                            Text("КОНТРОЛЬНЫЕ ТОЧКИ ЭТАПОВ (${checkpoints.size})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        items(checkpoints, key = { it.id }) { cp ->
                            val cpColor = when (cp.status) {
                                "Completed" -> EmeraldSuccess
                                "Running" -> MaterialTheme.colorScheme.primary
                                "Interrupted" -> AmberSecondary
                                "Failed" -> CoralError
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            WorkstationCard {
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("${cp.stepIndex + 1}. ${cp.title}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                                        StatusPill(cp.status, cpColor, dot = false)
                                    }
                                    Text(
                                        "инструмент: ${cp.toolName} • попыток: ${cp.attempts}" + if (cp.isIrreversible) " • необратимо" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (cp.verifiedFacts.isNotBlank()) {
                                        Text("Факты: ${cp.verifiedFacts}", style = MaterialTheme.typography.labelSmall, color = EmeraldSuccess)
                                    }
                                    if (cp.assumptions.isNotBlank()) {
                                        Text("Предположения: ${cp.assumptions}", style = MaterialTheme.typography.labelSmall, color = AmberSecondary)
                                    }
                                    if (cp.errorReason.isNotBlank()) {
                                        Text("Ошибка: ${cp.errorReason}", style = MaterialTheme.typography.labelSmall, color = CoralError)
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Spacer(Modifier.height(4.dp))
                        Text("ЖУРНАЛ ВЫПОЛНЕНИЯ (${logs.size})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(logs, key = { it.id }) { l ->
                        Text(
                            "[${l.level}] ${l.message}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                            color = when (l.level) {
                                "ERROR" -> CoralError
                                "WARN" -> AmberSecondary
                                "TOOL" -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                }
                if (task.status in listOf("interrupted", "paused", "failed")) {
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            opsViewModel.resumeWorkerTask(task)
                            inspectTask = null
                        },
                        modifier = Modifier.fillMaxWidth().testTag("worker_resume_button"),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Возобновить с контрольной точки")
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun ToolShortcutTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    testTag: String,
) {
    Surface(
        modifier = Modifier
            .width(114.dp)
            .clickable(onClick = onClick)
            .testTag(testTag),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.height(6.dp))
            Text(label, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium), maxLines = 1)
        }
    }
}

@Composable
private fun WorkerTaskCard(
    task: WorkerTaskEntity,
    onOpenLogs: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onApprove: () -> Unit,
    onDelete: () -> Unit,
) {
    val color = when (task.status) {
        "completed" -> EmeraldSuccess
        "running", "planning" -> MaterialTheme.colorScheme.primary
        "waiting_for_user", "paused", "interrupted" -> AmberSecondary
        "failed" -> CoralError
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    WorkstationCard(modifier = Modifier.clickable(onClick = onOpenLogs)) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(task.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                StatusPill(task.status, color)
            }
            Spacer(Modifier.height(4.dp))
            Text(task.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { if (task.totalSteps > 0) task.currentStepIndex.toFloat() / task.totalSteps else 0f },
                modifier = Modifier.fillMaxWidth().height(5.dp),
                color = color,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            Spacer(Modifier.height(4.dp))
            Text("Этап ${task.currentStepIndex}/${task.totalSteps} • Далее: ${task.nextStep}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (task.requiresUserConfirmation) {
                Spacer(Modifier.height(8.dp))
                Button(onClick = onApprove, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Подтвердить и продолжить")
                }
            } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (task.status == "running") {
                        IconButton(onClick = onPause) { Icon(Icons.Default.Pause, contentDescription = "Пауза", tint = AmberSecondary) }
                    } else if (task.status in listOf("paused", "queued", "failed", "interrupted")) {
                        IconButton(onClick = onResume) { Icon(Icons.Default.PlayArrow, contentDescription = "Продолжить", tint = EmeraldSuccess) }
                    }
                    IconButton(onClick = onDelete) { Icon(Icons.Default.DeleteOutline, contentDescription = "Удалить", tint = CoralError) }
                }
            }
        }
    }
}
