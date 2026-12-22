package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Hexagon
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.engine.BinaryAnalyzerEngine
import com.example.ui.components.CodeBlockBox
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
fun DocumentLabScreen(
    opsViewModel: OperationsViewModel,
    onBack: () -> Unit,
) {
    val activeDoc by opsViewModel.activeDocument.collectAsStateWithLifecycle()
    val docDiff by opsViewModel.docDiffResult.collectAsStateWithLifecycle()
    val records by opsViewModel.documentRecords.collectAsStateWithLifecycle()

    var searchQuery by remember { mutableStateOf("") }

    val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) opsViewModel.importDocument(uri)
    }
    val compareDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) opsViewModel.compareDocumentWith(uri)
    }
    val exportDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null && activeDoc != null) {
            opsViewModel.exportTextToUri(uri, activeDoc!!.summary + "\n\n" + docDiff.ifBlank { activeDoc!!.contentText })
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                },
                title = { Text("Document Lab", style = MaterialTheme.typography.titleLarge) },
                actions = {
                    IconButton(onClick = { openDoc.launch(arrayOf("*/*")) }, modifier = Modifier.testTag("doc_import_btn")) {
                        Icon(Icons.Default.FolderOpen, contentDescription = "Импорт файла")
                    }
                    if (activeDoc != null) {
                        IconButton(onClick = { compareDoc.launch(arrayOf("*/*")) }) {
                            Icon(Icons.Default.CompareArrows, contentDescription = "Сравнить")
                        }
                        IconButton(onClick = { exportDoc.launch("report_${activeDoc!!.fileName}.txt") }) {
                            Icon(Icons.Default.Download, contentDescription = "Экспорт")
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (activeDoc == null) {
                item {
                    EmptyStateCard(
                        icon = Icons.Default.Description,
                        title = "Импортируйте документ через SAF",
                        subtitle = "Поддержка: TXT, MD, DOCX, XLSX (архив), CSV, JSON, XML, ZIP, C++, Java, Python, GGUF, BIN, DAT, OBJ, STL.",
                    )
                    Button(
                        onClick = { openDoc.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    ) { Text("Выбрать файл") }
                }
            } else {
                val doc = activeDoc!!
                item {
                    WorkstationCard {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(doc.fileName, style = MaterialTheme.typography.titleMedium)
                            Text(doc.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("SHA-256: ${doc.sha256.take(20)}… • ${opsViewModel.formatBytes(doc.sizeBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                item {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Поиск внутри документа") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (searchQuery.isNotBlank()) {
                    val matches = doc.contentText.lineSequence().mapIndexedNotNull { idx, line ->
                        if (line.contains(searchQuery, ignoreCase = true)) "[${idx + 1}] $line" else null
                    }.take(40).toList()
                    item {
                        WorkstationCard {
                            Column {
                                Text("Найдено строк: ${matches.size}", style = MaterialTheme.typography.labelMedium)
                                Spacer(Modifier.height(4.dp))
                                CodeBlockBox(if (matches.isEmpty()) "Совпадений нет" else matches.joinToString("\n"))
                            }
                        }
                    }
                }
                if (docDiff.isNotBlank()) {
                    item {
                        WorkstationCard {
                            Column {
                                Text("Результат сравнения", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(4.dp))
                                CodeBlockBox(docDiff.take(4000))
                            }
                        }
                    }
                }
                item {
                    CodeBlockBox(doc.contentText.take(12_000))
                }
            }

            if (records.isNotEmpty()) {
                item {
                    Text("НЕДАВНИЕ ДОКУМЕНТЫ (${records.size})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(records.take(10), key = { it.id }) { rec ->
                    WorkstationCard {
                        Column {
                            Text(rec.fileName, style = MaterialTheme.typography.titleSmall)
                            Text("${opsViewModel.formatBytes(rec.sizeBytes)} • SHA ${rec.sha256.take(10)}…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BinaryAnalyzerScreen(
    opsViewModel: OperationsViewModel,
    onBack: () -> Unit,
) {
    val report by opsViewModel.binaryReport.collectAsStateWithLifecycle()
    val diffText by opsViewModel.binaryDiffResult.collectAsStateWithLifecycle()
    val hexOffset by opsViewModel.hexOffset.collectAsStateWithLifecycle()

    var stubLang by remember { mutableIntStateOf(0) } // 0 = Python, 1 = C++

    val openBin = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) opsViewModel.inspectBinaryUri(uri)
    }
    val diffBin = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) opsViewModel.diffBinaryWith(uri)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                },
                title = { Text("Binary Format Analyzer", style = MaterialTheme.typography.titleLarge) },
                actions = {
                    IconButton(onClick = { openBin.launch(arrayOf("*/*")) }, modifier = Modifier.testTag("binary_open_btn")) {
                        Icon(Icons.Default.FolderOpen, contentDescription = "Открыть бинарник")
                    }
                    if (report != null) {
                        IconButton(onClick = { diffBin.launch(arrayOf("*/*")) }) {
                            Icon(Icons.Default.CompareArrows, contentDescription = "Сравнить бинарники")
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (report == null) {
                item {
                    EmptyStateCard(
                        icon = Icons.Default.Hexagon,
                        title = "Выберите бинарный файл",
                        subtitle = "HEX Viewer, сигнатуры (GGUF/ELF/PE/ZIP/PNG/PDF/SQLite/WASM), энтропия по блокам, строки со смещениями, diff и генерация черновиков C++/Python.",
                    )
                    Button(
                        onClick = { openBin.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    ) { Text("Открыть .bin / .dat / .gguf") }
                }
            } else {
                val r = report!!
                item {
                    WorkstationCard {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(r.fileName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                StatusPill(
                                    label = "H=${"%.2f".format(r.overallEntropy)}",
                                    color = when {
                                        r.overallEntropy >= 7.5 -> CoralError
                                        r.overallEntropy >= 5.5 -> AmberSecondary
                                        else -> EmeraldSuccess
                                    }
                                )
                            }
                            Text("Сигнатура: ${r.detectedSignature}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                            Text("Размер: ${opsViewModel.formatBytes(r.sizeBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                // Shannon Block Entropy Canvas chart
                if (r.blockEntropies.isNotEmpty()) {
                    item {
                        WorkstationCard {
                            Column {
                                Text("Энтропия по блокам (0..8 бит/байт)", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(8.dp))
                                val lowColor = EmeraldSuccess
                                val midColor = AmberSecondary
                                val highColor = CoralError
                                val bgColor = MaterialTheme.colorScheme.surfaceContainerLowest
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(92.dp)
                                        .background(bgColor, MaterialTheme.shapes.small)
                                        .padding(6.dp)
                                ) {
                                    val count = r.blockEntropies.size
                                    val barW = size.width / count.coerceAtLeast(1)
                                    r.blockEntropies.forEachIndexed { idx, h ->
                                        val norm = (h / 8f).coerceIn(0.03f, 1f)
                                        val barH = size.height * norm
                                        val color = when {
                                            h >= 7.2f -> highColor
                                            h >= 5.2f -> midColor
                                            else -> lowColor
                                        }
                                        drawRect(
                                            color = color,
                                            topLeft = Offset(idx * barW + 1f, size.height - barH),
                                            size = Size((barW - 2f).coerceAtLeast(1f), barH),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Paginated HEX Viewer
                item {
                    WorkstationCard {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("HEX Viewer (0x${hexOffset.toString(16).uppercase()})", style = MaterialTheme.typography.titleSmall)
                                Row {
                                    IconButton(onClick = { opsViewModel.pageHexOffset(-512) }) {
                                        Icon(Icons.AutoMirrored.Filled.NavigateBefore, contentDescription = "Назад 512Б")
                                    }
                                    IconButton(onClick = { opsViewModel.pageHexOffset(512) }) {
                                        Icon(Icons.AutoMirrored.Filled.NavigateNext, contentDescription = "Вперёд 512Б")
                                    }
                                }
                            }
                            CodeBlockBox(r.hexPreview)
                        }
                    }
                }

                item {
                    WorkstationCard {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Гипотезы (требуют проверки на образцах)", style = MaterialTheme.typography.titleSmall)
                            r.hypotheses.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                            Spacer(Modifier.height(4.dp))
                            Text("Повторяющиеся блоки:", style = MaterialTheme.typography.labelMedium)
                            Text(r.repeatingBlocksHint, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily))
                        }
                    }
                }

                if (r.interestingStrings.isNotEmpty()) {
                    item {
                        WorkstationCard {
                            Column {
                                Text("ASCII строки и смещения", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(4.dp))
                                CodeBlockBox(r.interestingStrings.joinToString("\n") { (off, str) -> "0x%06X  %s".format(off, str) })
                            }
                        }
                    }
                }

                if (diffText.isNotBlank()) {
                    item {
                        WorkstationCard {
                            Column {
                                Text("Побайтовое сравнение", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(4.dp))
                                CodeBlockBox(diffText)
                            }
                        }
                    }
                }

                item {
                    WorkstationCard {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Черновик парсера:", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.width(4.dp))
                                FilterChip(selected = stubLang == 0, onClick = { stubLang = 0 }, label = { Text("Python") })
                                FilterChip(selected = stubLang == 1, onClick = { stubLang = 1 }, label = { Text("C++") })
                            }
                            Spacer(Modifier.height(6.dp))
                            val sampleMagic = r.detectedSignature.take(16)
                            CodeBlockBox(
                                if (stubLang == 0) BinaryAnalyzerEngine.generatePythonStub(r.fileName, sampleMagic)
                                else BinaryAnalyzerEngine.generateCppStub(r.fileName, sampleMagic)
                            )
                        }
                    }
                }
            }
        }
    }
}
