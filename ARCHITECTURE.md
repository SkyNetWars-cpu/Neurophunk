# NexusLocal — Архитектура и техническая документация

## 1. Назначение и целевая платформа
**NexusLocal** — автономная локальная AI-рабочая станция для Android (без root, локальный приоритет, офлайн-память и инструменты).

- **Базовое устройство:** Samsung Galaxy S20 FE (Snapdragon 865, Adreno 650, 6–8 ГБ RAM, `arm64-v8a`).
- **Режим вычислений:** преимущественно CPU (`llama.cpp`, 4 потока для баланса скорости и нагрева).
- **Внешний режим:** OpenAI-совместимый HTTP/SSE клиент (`llama-server`, Ollama, LM Studio, vLLM) с ключами в Android Keystore (AES-256-GCM).

### Ограничения Snapdragon 865 / Android
1. **RAM:** ~6–8 ГБ всего; ~2.8 ГБ зарезервировано системой/UI. Безопасный потолок GGUF — ~1.8–2.1 ГБ (`Q4_K_M` для 1.5B–3B) на 6 ГБ и до ~3.2 ГБ на 8 ГБ. Одновременно загружается только **одна** модель.
2. **GPU (Adreno 650):** OpenCL-ускорение `llama.cpp` нестабильно и ограничено на Adreno 6xx (в PocketPal AI GPU-ускорение ориентировано на Adreno 7xx+). По умолчанию используется CPU-режим.
3. **ABI:** предсобранный `org.codeshipping:llama-kotlin-android:0.1.0` включает `arm64-v8a` (`libllama-android.so`) и `x86_64`, а также `libc++_shared.so`. При отсутствии нативного backend `UnsatisfiedLinkError` перехватывается безопасно с переходом на внешний сервер.

## 2. Анализ PocketPal AI и повторно используемых подходов
Из архитектуры **PocketPal AI** (`llama.cpp` + `GGUF` + `Pals` + `AgentRunner`) заимствованы ключевые проверенные идеи:
- **Не включать веса моделей в APK** — загрузка GGUF с Hugging Face с поддержкой `Range` докачки и проверкой SHA-256 либо импорт через Android SAF.
- **Профилирование под железо** (`ResourceMonitor`: RAM, хранилище, ядра CPU, ABI, thermal status API 29+).
- **Изолированные профили/роли** (`SystemPromptEntity` уровней `global / project / persona / task / tool`).
- **Строго контролируемый вызов инструментов** через Kotlin-движки (`Tool Engine`) вместо произвольных команд модели.

## 3. Модульная структура (`com.example`)
- `core/`: `AppContainer` (ручной DI + автопроверка прерванных задач), `SettingsStore` (DataStore), `SecureKeyStore` (Android Keystore AES-GCM), `ResourceMonitor`, `MemoryEstimator` (веса + KV-кэш + буферы + native overhead + резерв Android + профили S865), `NetworkSecurityHelper` (валидация URL, защита от приватных/служебных IP, проверка редиректов, редактирование секретов).
- `data/db/`: `Entities.kt`, `Daos.kt`, `DatabaseSeed.kt`, `NexusDatabase.kt` (Room **v2** с неразрушающей миграцией `MIGRATION_1_2`, таблицами `worker_step_checkpoints` и `benchmark_results` + SQLite **FTS5** `memory_fts`).
- `data/repository/`: `WorkstationRepository.kt` (единый слой доступа, FTS5 поиск с `LIKE` fallback, чекпоинты/восстановление, бенчмарки, сборка промпта, JSONL экспорт).
- `domain/engine/`:
  - `GgufParser.kt` — бинарный парсер заголовков GGUF v2/v3 + проверка совместимости с RAM.
  - `ContextEngine.kt` — оценка токенов (RU/EN), LLM-суммирование со строгим JSON и проверкой полноты, защита от потерь при повторных сжатиях, поиск по архиву (`вспомни из архива:`), детерминированный fallback.
  - `InferenceEngine.kt` — реальный по-токенный streaming `llama.cpp` (`org.codeshipping:llama-kotlin-android:0.1.0`) с `cancelGeneration()`, защитой Mutex/AtomicReference от гонок, pre-load проверкой RAM, обработкой `OutOfMemoryError`, OpenAI SSE клиентом, метриками (TTFT, tok/s, загрузка/выгрузка, ошибки/отмены) и бенчмарком 4/6/8 потоков.
  - `ModelDownloadManager.kt` — API Hugging Face + HTTPS-only `Range`-загрузчик с лимитом редиректов + SHA-256.
  - `FeedbackLearningEngine.kt` — распознавание исправлений, поиск противоречий в FTS5, сохранение правил и тестовых примеров.
  - `WebResearchEngine.kt` — OkHttp (`createSafeResearchClient`, валидация каждого редиректа и публичных URL) + Jsoup + Silent Research очередь.
  - `WorkerEngine.kt` — LLM-планирование JSON (`dependsOnIndex`, `tool`, `successCriteria`, `isIrreversible`) с fallback, чекпоинты ДО/ПОСЛЕ каждого этапа, безопасное восстановление (пропуск уже завершённых необратимых этапов), повторы, адаптивная правка плана и `StepVerifier` (факты vs предположения).
  - `DocumentLabEngine.kt` — SAF импорт (TXT/MD/DOCX/ZIP/CSV/JSON/XML/C++/Java/Python/GGUF/BIN), поиск, diff, резюме.
  - `BinaryAnalyzerEngine.kt` — HEX viewer, сигнатуры, блочная энтропия Шеннона, строки со смещениями, diff, черновики C++/Python.
  - `BackupRestoreEngine.kt` — ZIP экспорт/импорт всех таблиц с проверкой SHA-256 манифеста.
  - `SpeechController.kt` — Android `TextToSpeech` и `SpeechRecognizer`.
- `service/`: `WorkstationForegroundService.kt`, `WorkerRecoveryWorker.kt` (WorkManager).
- `ui/`: `theme/`, `components/`, `navigation/`, `viewmodel/`, `screens/`.

## 4. Зависимости (`gradle/libs.versions.toml`)
- Jetpack Compose BOM `2026.06.01`, Material 3, Navigation Compose `2.8.9` (type-safe `@Serializable`).
- Room `2.7.0` (KSP) + SQLite FTS5.
- DataStore Preferences `1.1.7`.
- WorkManager `2.12.0`.
- OkHttp `4.10.0`, Jsoup `1.18.3`, Kotlinx Serialization JSON `1.13.0`.
- `org.codeshipping:llama-kotlin-android:0.1.0` (API 24+, `arm64-v8a` и `x86_64`, нативный callback streaming `Flow<String>` + `cancelGeneration()`).

## 5. Честный статус и ограничения среды
- **Реализовано:** по-токенный локальный streaming и отмена, LLM-сжатие контекста с проверкой и защитой от повторных потерь, LLM-планирование Worker с зависимостями/чекпоинтами/восстановлением и `StepVerifier`, WorkManager recovery check, `MemoryEstimator` + профили S865, бенчмарк 4/6/8 потоков с сохранением в Room, `res/xml/network_security_config.xml` (HTTPS по умолчанию; HTTP только `localhost`/`127.0.0.1`/`10.0.2.2`), проверка URL/редиректов и редактирование секретов.
- **Ограничения и TODO:**
  1. **Сетевая политика Android XML:** `network_security_config.xml` не поддерживает CIDR-маски (`192.168.*`), поэтому для удалённых LAN-серверов на Android 9+ рекомендуется HTTPS-прокси (например, Caddy/nginx с локальным CA); `localhost`/`127.0.0.1`/`10.0.2.2` разрешены по HTTP.
  2. **Проверка на реальном устройстве:** в облачной среде сборки нет физического Samsung Galaxy S20 FE / ADB / эмулятора, поэтому реальные замеры tok/s, нагрева и поведения LMK на Snapdragon 865 требуют прогона на устройстве.
  3. **Git-репозиторий:** рабочая директория не инициализирована как git-репозиторий, коммиты и ветки внутри среды недоступны.
  4. Глубокий текстовый парсинг PDF/XLSX (Apache POI / PdfBox-Android) и mDNS-поиск `llama-server` остаются в списке улучшений.
