package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.PerformanceProfile
import com.example.core.RamRequirementEstimate
import com.example.data.db.ModelEntity
import com.example.ui.components.ConfirmDangerDialog
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.MetricTile
import com.example.ui.components.StatusPill
import com.example.ui.components.WorkstationCard
import com.example.ui.theme.AmberSecondary
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.OperationsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(
    opsViewModel: OperationsViewModel,
    mainViewModel: MainViewModel,
) {
    val settings by mainViewModel.settings.collectAsStateWithLifecycle()
    val runtime by mainViewModel.runtimeState.collectAsStateWithLifecycle()
    val models by opsViewModel.installedModels.collectAsStateWithLifecycle()
    val telemetry by opsViewModel.telemetry.collectAsStateWithLifecycle()
    val download by opsViewModel.downloadProgress.collectAsStateWithLifecycle()
    val hfResults by opsViewModel.hfResults.collectAsStateWithLifecycle()
    val hfSearching by opsViewModel.hfSearching.collectAsStateWithLifecycle()
    val repoFiles by opsViewModel.selectedRepoFiles.collectAsStateWithLifecycle()
    val serverTestStatus by opsViewModel.serverTestStatus.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) }
    var hfQuery by remember { mutableStateOf("Qwen2.5-3B-Instruct-GGUF") }
    var editingModel by remember { mutableStateOf<ModelEntity?>(null) }
    var deletingModel by remember { mutableStateOf<ModelEntity?>(null) }
    var warningLoadModel by remember { mutableStateOf<Pair<ModelEntity, RamRequirementEstimate>?>(null) }

    val ggufImporter = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) opsViewModel.importLocalGgufUri(uri)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = { Text("Модели и Runtime", style = MaterialTheme.typography.headlineSmall) },
                actions = {
                    IconButton(
                        onClick = { ggufImporter.launch(arrayOf("*/*")) },
                        modifier = Modifier.testTag("models_import_gguf_button"),
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = "Импорт локального GGUF")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Live hardware bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricTile(
                    title = "RAM доступно",
                    value = opsViewModel.formatBytes(telemetry.availableRamBytes),
                    subtitle = "лимит ~${telemetry.recommendedMaxModelMb} МБ • ${telemetry.recommendedThreads}T",
                    accentColor = if (telemetry.ramUsageFraction > 0.8f) CoralError else MaterialTheme.colorScheme.primary,
                    progress = telemetry.ramUsageFraction,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    title = "Хранилище",
                    value = opsViewModel.formatBytes(telemetry.availableStorageBytes),
                    subtitle = if (telemetry.isArm64) "arm64-v8a OK" else telemetry.supportedAbis.firstOrNull() ?: "?",
                    accentColor = if (telemetry.isArm64) EmeraldSuccess else AmberSecondary,
                    progress = telemetry.storageUsageFraction,
                    modifier = Modifier.weight(1f),
                )
            }

            if (download.isActive || download.error.isNotBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, if (download.error.isNotBlank()) CoralError else MaterialTheme.colorScheme.primary),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = download.fileName.ifBlank { "Загрузка GGUF" },
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (download.isActive) {
                                TextButton(onClick = { opsViewModel.cancelDownload() }) { Text("Пауза") }
                            }
                        }
                        if (download.isActive) {
                            LinearProgressIndicator(
                                progress = { download.fraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "${opsViewModel.formatBytes(download.downloadedBytes)} / ${opsViewModel.formatBytes(download.totalBytes)} • ${opsViewModel.formatBytes(download.speedBytesPerSec)}/с",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        if (download.error.isNotBlank()) {
                            Text(download.error, style = MaterialTheme.typography.bodySmall, color = CoralError)
                        }
                    }
                }
            }

            TabRow(selectedTabIndex = selectedTab, containerColor = MaterialTheme.colorScheme.background) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Локальные (${models.size})") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Hugging Face") })
                Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Сервер PC") })
            }

            when (selectedTab) {
                0 -> {
                    if (models.isEmpty()) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            EmptyStateCard(
                                icon = Icons.Default.Memory,
                                title = "Нет установленных GGUF",
                                subtitle = "Импортируйте локальный .gguf через значок папки или скачайте квантованную модель с Hugging Face. Для S20 FE рекомендуются Q4_K_M до ~2 ГБ.",
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Button(onClick = { ggufImporter.launch(arrayOf("*/*")) }) {
                                    Text("Импорт GGUF")
                                }
                                Spacer(Modifier.width(10.dp))
                                OutlinedButton(onClick = { selectedTab = 1 }) {
                                    Text("Поиск HF")
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(models, key = { it.id }) { mdl ->
                                val isLoaded = runtime.loadedModelId == mdl.id && runtime.isModelLoaded
                                val ramEst = remember(mdl.id, mdl.contextLength, mdl.batchSize, mdl.fileSizeBytes, telemetry.availableRamBytes) {
                                    opsViewModel.estimateModelRam(mdl)
                                }
                                WorkModelCard(
                                    model = mdl,
                                    sizeText = opsViewModel.formatBytes(mdl.fileSizeBytes),
                                    ramEstimate = ramEst,
                                    isLoaded = isLoaded,
                                    onApplyProfile = { profile -> opsViewModel.applyPerformanceProfile(mdl, profile) },
                                    onLoadOrUnload = {
                                        if (isLoaded) opsViewModel.unloadModel()
                                        else when (ramEst.riskLevel) {
                                            "BLOCK" -> opsViewModel.loadModelIntoRuntime(mdl, bypassRamWarning = false)
                                            "WARN" -> warningLoadModel = mdl to ramEst
                                            else -> opsViewModel.loadModelIntoRuntime(mdl, bypassRamWarning = false)
                                        }
                                    },
                                    onTune = { editingModel = mdl },
                                    onDelete = { deletingModel = mdl },
                                )
                            }
                        }
                    }
                }

                1 -> {
                    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = hfQuery,
                                onValueChange = { hfQuery = it },
                                label = { Text("Поиск GGUF на Hugging Face") },
                                singleLine = true,
                                modifier = Modifier.weight(1f).testTag("hf_search_field"),
                            )
                            Button(
                                onClick = { opsViewModel.searchHuggingFace(hfQuery) },
                                enabled = !hfSearching,
                                modifier = Modifier.testTag("hf_search_button"),
                            ) {
                                if (hfSearching) CircularProgressIndicator(modifier = Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
                                else Icon(Icons.Default.Search, contentDescription = "Найти")
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (hfResults.isNotEmpty()) {
                                item(key = "search_header") {
                                    Text(
                                        "Результаты поиска (${hfResults.size})",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                                items(hfResults, key = { it.repoId }) { item ->
                                    WorkstationCard {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { opsViewModel.loadRepoFiles(item.repoId) },
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(item.repoId, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text("↓ ${item.downloads} • ♥ ${item.likes}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Icon(Icons.Default.CloudDownload, contentDescription = "Файлы", tint = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                }
                            }
                            item(key = "presets_3b_header") {
                                Text(
                                    "Готовые ссылки на модели ~3B (Q4_K_M)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                            items(com.example.domain.engine.RECOMMENDED_3B_MODELS, key = { it.id }) { preset ->
                                WorkstationCard {
                                    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                preset.title,
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                                modifier = Modifier.weight(1f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            StatusPill(label = "${preset.paramsLabel} • ${preset.sizeLabel}", color = EmeraldSuccess)
                                        }
                                        Text(
                                            preset.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            preset.repoUrl,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Button(
                                                onClick = { opsViewModel.downloadPresetModel(preset) },
                                                enabled = !download.isActive,
                                                modifier = Modifier.weight(1f).testTag("preset_download_${preset.id}"),
                                            ) {
                                                Icon(Icons.Default.CloudDownload, contentDescription = null)
                                                Spacer(Modifier.width(6.dp))
                                                Text("Скачать Q4_K_M")
                                            }
                                            OutlinedButton(
                                                onClick = { opsViewModel.loadRepoFiles(preset.repoId) },
                                                modifier = Modifier.testTag("preset_files_${preset.id}"),
                                            ) {
                                                Text("Все файлы")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                2 -> {
                    var url by remember(settings.externalServerUrl) { mutableStateOf(settings.externalServerUrl) }
                    var modelName by remember(settings.externalServerModel) { mutableStateOf(settings.externalServerModel) }
                    var apiKey by remember { mutableStateOf("") }

                    LazyColumn(
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item {
                            WorkstationCard {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("Подключение внешнего сервера", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "Совместимо с llama-server, Ollama, LM Studio и vLLM (OpenAI SSE /v1/chat/completions). По умолчанию требуется HTTPS; HTTP разрешён только для localhost / 127.0.0.1 / 10.0.2.2 (для LAN-сервера используйте HTTPS-прокси). API-ключ шифруется через Android Keystore.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    OutlinedTextField(
                                        value = url,
                                        onValueChange = { url = it },
                                        label = { Text("URL сервера") },
                                        placeholder = { Text("https://my-pc.local:8443 или http://127.0.0.1:8080") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth().testTag("server_url_field"),
                                    )
                                    OutlinedTextField(
                                        value = modelName,
                                        onValueChange = { modelName = it },
                                        label = { Text("Имя модели") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    OutlinedTextField(
                                        value = apiKey,
                                        onValueChange = { apiKey = it },
                                        label = { Text("API ключ (опционально, Keystore)") },
                                        visualTransformation = PasswordVisualTransformation(),
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Button(
                                        onClick = { opsViewModel.saveAndTestExternalServer(url, modelName, apiKey) },
                                        modifier = Modifier.fillMaxWidth().testTag("server_test_button"),
                                    ) {
                                        Text("Сохранить и проверить /v1/models")
                                    }
                                    if (serverTestStatus.isNotBlank()) {
                                        Text(
                                            serverTestStatus,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (serverTestStatus.startsWith("OK")) EmeraldSuccess else CoralError,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Repo GGUF files picker
    repoFiles?.let { (repoId, files) ->
        AlertDialog(
            onDismissRequest = { opsViewModel.clearRepoFiles() },
            title = { Text(repoId.substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                if (files.isEmpty()) {
                    Text("В корне репозитория нет файлов .gguf.")
                } else {
                    LazyColumn(modifier = Modifier.height(280.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(files, key = { it.fileName }) { f ->
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    opsViewModel.clearRepoFiles()
                                    opsViewModel.downloadGgufModel(repoId, f)
                                },
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(f.fileName, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily))
                                    Text(
                                        "${opsViewModel.formatBytes(f.sizeBytes)} • SHA256: ${if (f.sha256.isNotBlank()) f.sha256.take(10) + "…" else "нет"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { opsViewModel.clearRepoFiles() }) { Text("Закрыть") } }
        )
    }

    // Per-model parameter tuning dialog
    editingModel?.let { m ->
        var threads by remember(m.id) { mutableIntStateOf(m.threads) }
        var ctx by remember(m.id) { mutableIntStateOf(m.contextLength) }
        var temp by remember(m.id) { mutableFloatStateOf(m.temperature) }
        var topP by remember(m.id) { mutableFloatStateOf(m.topP) }
        var repeat by remember(m.id) { mutableFloatStateOf(m.repeatPenalty) }

        AlertDialog(
            onDismissRequest = { editingModel = null },
            title = { Text("Параметры: ${m.displayName}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("CPU потоки: $threads (рек. ${telemetry.recommendedThreads})", style = MaterialTheme.typography.labelMedium)
                    Slider(value = threads.toFloat(), onValueChange = { threads = it.toInt() }, valueRange = 1f..8f, steps = 6)
                    Text(
                        "На мобильных SoC (Snapdragon 865: 1+3+4 ядер) рост потоков нелинейный; проверьте 4/6/8T в бенчмарке.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text("Context length: $ctx", style = MaterialTheme.typography.labelMedium)
                    Slider(value = ctx.toFloat(), onValueChange = { ctx = (it.toInt() / 512) * 512 }, valueRange = 512f..4096f, steps = 6)
                    Text("Temperature: ${"%.2f".format(temp)}", style = MaterialTheme.typography.labelMedium)
                    Slider(value = temp, onValueChange = { temp = it }, valueRange = 0f..1.5f)
                    Text("Top-P: ${"%.2f".format(topP)}", style = MaterialTheme.typography.labelMedium)
                    Slider(value = topP, onValueChange = { topP = it }, valueRange = 0.1f..1.0f)
                    Text("Repeat penalty: ${"%.2f".format(repeat)}", style = MaterialTheme.typography.labelMedium)
                    Slider(value = repeat, onValueChange = { repeat = it }, valueRange = 1.0f..1.5f)
                }
            },
            confirmButton = {
                Button(onClick = {
                    opsViewModel.updateModelConfig(
                        m.copy(threads = threads, contextLength = ctx, temperature = temp, topP = topP, repeatPenalty = repeat)
                    )
                    editingModel = null
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { editingModel = null }) { Text("Отмена") } }
        )
    }

    deletingModel?.let { m ->
        ConfirmDangerDialog(
            title = "Удалить модель?",
            message = "Файл ${m.fileName} (${opsViewModel.formatBytes(m.fileSizeBytes)}) будет удалён с устройства.",
            confirmLabel = "Удалить",
            onConfirm = {
                opsViewModel.deleteModel(m)
                deletingModel = null
            },
            onDismiss = { deletingModel = null },
        )
    }

    warningLoadModel?.let { (m, est) ->
        AlertDialog(
            onDismissRequest = { warningLoadModel = null },
            title = { Text("Предупреждение RAM") },
            text = {
                Text(
                    "${est.explanation}\n\nВсё равно попробовать загрузить ${m.displayName}?",
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                Button(onClick = {
                    opsViewModel.loadModelIntoRuntime(m, bypassRamWarning = true)
                    warningLoadModel = null
                }) { Text("Загрузить с риском") }
            },
            dismissButton = {
                TextButton(onClick = { warningLoadModel = null }) { Text("Отмена") }
            },
        )
    }
}

@Composable
private fun WorkModelCard(
    model: ModelEntity,
    sizeText: String,
    ramEstimate: RamRequirementEstimate,
    isLoaded: Boolean,
    onApplyProfile: (PerformanceProfile) -> Unit,
    onLoadOrUnload: () -> Unit,
    onTune: () -> Unit,
    onDelete: () -> Unit,
) {
    val riskColor = when (ramEstimate.riskLevel) {
        "BLOCK" -> CoralError
        "WARN" -> AmberSecondary
        else -> EmeraldSuccess
    }
    WorkstationCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    model.displayName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                StatusPill(
                    label = if (isLoaded) "В RAM" else "RAM: ${ramEstimate.riskLevel}",
                    color = if (isLoaded) EmeraldSuccess else riskColor,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "$sizeText • ${model.architecture.ifBlank { "?" }} • ${model.quantization.ifBlank { "GGUF" }} • v${model.ggufVersion} • ${model.threads}T / ${model.contextLength} ctx",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Оценка RAM: ~${ramEstimate.totalRequiredMb} МБ (веса ${ramEstimate.weightsMb} + KV ${ramEstimate.kvCacheMb} + буф. ${ramEstimate.computeBuffersMb} + rt ${ramEstimate.nativeOverheadMb}; резерв OS ${ramEstimate.androidReserveMb} МБ)",
                style = MaterialTheme.typography.labelSmall,
                color = riskColor,
            )
            if (model.actualSha256.isNotBlank()) {
                Text(
                    "SHA-256: ${model.actualSha256.take(16)}… ${if (model.shaVerified) "✓" else ""}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (model.shaVerified) EmeraldSuccess else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (model.compatibilityNote.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(model.compatibilityNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PerformanceProfile.entries.forEach { profile ->
                    val selected = model.threads == profile.recommendedThreads && model.contextLength == profile.recommendedContext
                    FilterChip(
                        selected = selected,
                        onClick = { onApplyProfile(profile) },
                        label = { Text("${profile.label} (${profile.recommendedThreads}T)") },
                        modifier = Modifier.testTag("profile_chip_${profile.name.lowercase()}"),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onLoadOrUnload,
                    enabled = isLoaded || ramEstimate.riskLevel != "BLOCK",
                    modifier = Modifier.weight(1f).testTag("model_load_button"),
                ) {
                    Icon(if (isLoaded) Icons.Default.Stop else Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            isLoaded -> "Выгрузить"
                            ramEstimate.riskLevel == "BLOCK" -> "Заблокировано (OOM)"
                            else -> "Загрузить"
                        }
                    )
                }
                IconButton(onClick = onTune) {
                    Icon(Icons.Default.Tune, contentDescription = "Параметры")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = "Удалить", tint = CoralError)
                }
            }
        }
    }
}
