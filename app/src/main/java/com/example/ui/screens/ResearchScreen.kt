package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.db.ResearchSourceEntity
import com.example.ui.components.CodeBlockBox
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.StatusPill
import com.example.ui.components.WorkstationCard
import com.example.ui.theme.AmberSecondary
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.viewmodel.OperationsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResearchScreen(opsViewModel: OperationsViewModel) {
    val sources by opsViewModel.researchSources.collectAsStateWithLifecycle()
    val tasks by opsViewModel.researchTasks.collectAsStateWithLifecycle()
    val runState by opsViewModel.researchRunState.collectAsStateWithLifecycle()

    var urlInput by remember { mutableStateOf("") }
    var domainFilter by remember { mutableStateOf("") }
    var maxPages by remember { mutableIntStateOf(4) }
    var maxDepth by remember { mutableIntStateOf(1) }
    var inspectingSource by remember { mutableStateOf<ResearchSourceEntity?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = { Text("Центр исследований", style = MaterialTheme.typography.headlineSmall) },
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
                        Text("Web Research & Silent Research", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Извлечение текста, таблиц, кода и ссылок (OkHttp + Jsoup) с дедупликацией по SHA-256. Без обхода CAPTCHA и защит.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            label = { Text("URL документации / статьи / GitHub") },
                            placeholder = { Text("https://kotlinlang.org/docs/home.html") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("research_url_field"),
                        )
                        OutlinedTextField(
                            value = domainFilter,
                            onValueChange = { domainFilter = it },
                            label = { Text("Фильтр домена (опционально)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("Silent Research: до $maxPages стр., глубина $maxDepth", style = MaterialTheme.typography.labelSmall)
                        Slider(value = maxPages.toFloat(), onValueChange = { maxPages = it.toInt() }, valueRange = 1f..12f, steps = 10)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { opsViewModel.fetchSingleUrl(urlInput) },
                                modifier = Modifier.weight(1f).testTag("research_fetch_button"),
                            ) {
                                Text("Открыть URL")
                            }
                            if (runState.isRunning) {
                                OutlinedButton(
                                    onClick = { opsViewModel.stopSilentResearch() },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text("Стоп")
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { opsViewModel.startSilentResearch(urlInput, maxPages, maxDepth, domainFilter) },
                                    modifier = Modifier.weight(1f).testTag("research_silent_button"),
                                ) {
                                    Text("Silent")
                                }
                            }
                        }
                        if (runState.isRunning || runState.statusNote.isNotBlank()) {
                            LinearProgressIndicator(
                                progress = {
                                    if (runState.maxPages > 0) (runState.processed.toFloat() / runState.maxPages).coerceIn(0f, 1f) else 0f
                                },
                                modifier = Modifier.fillMaxWidth().height(4.dp),
                            )
                            Text(
                                "${runState.statusNote} ${runState.currentUrl}".trim(),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (runState.isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (tasks.isNotEmpty()) {
                item {
                    Text("ЗАДАЧИ SILENT RESEARCH", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(tasks.take(3), key = { it.id }) { t ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(t.query, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                StatusPill(t.status, if (t.status == "completed") EmeraldSuccess else AmberSecondary)
                            }
                            if (t.summary.isNotBlank()) Text(t.summary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            item {
                Text("СОХРАНЁННЫЕ ИСТОЧНИКИ (${sources.size})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (sources.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Default.Language,
                        title = "Источников пока нет",
                        subtitle = "Укажите URL для извлечения текста, таблиц и фрагментов кода. Каждый источник получает SHA-256 хэш и попадает в техническую базу памяти.",
                    )
                }
            } else {
                items(sources, key = { it.id }) { src ->
                    WorkstationCard(modifier = Modifier.clickable { inspectingSource = src }) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(src.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                IconButton(onClick = { opsViewModel.deleteResearchSource(src.id) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Удалить", tint = CoralError)
                                }
                            }
                            Text(src.canonicalUrl, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(4.dp))
                            Text(src.excerpt, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(4.dp))
                            Text("SHA-256: ${src.contentHashSha256.take(14)}… • ссылок: ${src.linksCount}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    inspectingSource?.let { src ->
        AlertDialog(
            onDismissRequest = { inspectingSource = null },
            title = { Text(src.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(modifier = Modifier.height(340.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(src.canonicalUrl, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                    Text(src.fullText.take(4000), style = MaterialTheme.typography.bodySmall)
                    if (src.codeBlocksJson.length > 4) {
                        Text("Фрагменты кода:", style = MaterialTheme.typography.labelMedium)
                        CodeBlockBox(src.codeBlocksJson.take(1500))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { inspectingSource = null }) { Text("Закрыть") } }
        )
    }
}
