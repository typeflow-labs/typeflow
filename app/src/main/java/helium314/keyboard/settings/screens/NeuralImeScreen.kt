// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.KeyboardTheme
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.neural.NeuralImeBridge
import helium314.keyboard.latin.neural.TouchDatasetCollector
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.createPrefKeyForBooleanSettings
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.neuralime.NeuralImeJni
import helium314.keyboard.neuralime.TelegramStreamingBootstrapper
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.filePicker
import helium314.keyboard.settings.preferences.OneUiFocusCard
import helium314.keyboard.settings.preferences.OneUiInsetDivider
import helium314.keyboard.settings.preferences.PreferenceCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class LearnedWordEntry(
    val word: String,
    val count: Int,
    val shielded: Boolean
)

@Composable
fun NeuralImeScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) }
    var showDiagnostics by remember { mutableStateOf(false) }

    var neuralEnabled by remember { mutableStateOf(prefs.getBoolean(NeuralImeBridge.PREF_NEURAL_ENABLED, true)) }
    var preferEOverYo by remember { mutableStateOf(prefs.getBoolean(NeuralImeBridge.PREF_NEURAL_NO_YO, true)) }
    var abstentionGate by remember { mutableStateOf(prefs.getBoolean(NeuralImeBridge.PREF_NEURAL_ABSTENTION_GATE, true)) }
    var tttLearning by remember { mutableStateOf(prefs.getBoolean(NeuralImeBridge.PREF_NEURAL_TTT_LEARNING, true)) }
    var dualLayout by remember { mutableStateOf(prefs.getBoolean(NeuralImeBridge.PREF_NEURAL_DUAL_LAYOUT, true)) }
    var cleanKeyHints by remember { mutableStateOf(prefs.getBoolean("typeflow_clean_key_hints", true)) }
    var autocorrectMode by remember { mutableIntStateOf(prefs.getInt(NeuralImeBridge.PREF_NEURAL_AUTOCORRECT_MODE, 1).coerceIn(0, 2)) }

    var vibrateOn by remember { mutableStateOf(prefs.getBoolean(Settings.PREF_VIBRATE_ON, Defaults.PREF_VIBRATE_ON)) }
    var vibrateMs by remember {
        mutableStateOf(prefs.getInt(Settings.PREF_VIBRATION_DURATION_SETTINGS, Defaults.PREF_VIBRATION_DURATION_SETTINGS).coerceIn(5, 60).toFloat())
    }
    var wordSwipeDelete by remember {
        mutableStateOf(prefs.getInt(Settings.PREF_DELETE_SWIPE, Defaults.PREF_DELETE_SWIPE) == 2)
    }
    val bottomPaddingPrefKey = remember { createPrefKeyForBooleanSettings(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX, 0, 2) }
    var bottomPadScale by remember {
        mutableStateOf(prefs.getFloat(bottomPaddingPrefKey, Defaults.PREF_BOTTOM_PADDING_SCALE[0]).coerceIn(0.5f, 1.8f))
    }

    var sandboxText by remember { mutableStateOf("") }
    var activeNightTheme by remember {
        mutableStateOf(prefs.getString(Settings.PREF_THEME_COLORS_NIGHT, KeyboardTheme.THEME_SAMSUNG_ONEUI_DARK) ?: KeyboardTheme.THEME_SAMSUNG_ONEUI_DARK)
    }

    var statsJson by remember { mutableStateOf("{}") }
    var learnedWords by remember { mutableStateOf<List<LearnedWordEntry>>(emptyList()) }
    var newWordInput by remember { mutableStateOf("") }
    var newWordShield by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var importBanner by remember { mutableStateOf("") }
    var isImporting by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        TouchDatasetCollector.ensureInitialized(ctx)
    }
    DisposableEffect(Unit) {
        onDispose {
            TouchDatasetCollector.stopSprint()
        }
    }

    var datasetOptIn by remember { mutableStateOf(TouchDatasetCollector.isOptInEnabled(ctx)) }
    val datasetStats by TouchDatasetCollector.statsFlow.collectAsState()
    val sprintEvent by TouchDatasetCollector.sprintEventFlow.collectAsState()
    var sprintCatIdx by remember { mutableIntStateOf(0) }
    var sprintActive by remember { mutableStateOf(false) }
    var sprintQueue by remember { mutableStateOf<List<String>>(emptyList()) }
    var sprintIdx by remember { mutableIntStateOf(0) }
    var sprintText by remember { mutableStateOf("") }
    var sprintLastNote by remember { mutableStateOf("") }
    var sprintStartMs by remember { mutableLongStateOf(0L) }
    var lastSeenSprintSeq by remember { mutableLongStateOf(sprintEvent.seq) }
    var confirmClearDataset by remember { mutableStateOf(false) }
    val sprintFocusRequester = remember { FocusRequester() }

    val activeSprintCategory = when (sprintCatIdx) {
        1 -> TouchDatasetCollector.SprintCategory.SLANG_RU
        2 -> TouchDatasetCollector.SprintCategory.TAP_RU
        else -> TouchDatasetCollector.SprintCategory.SWIPE_RU
    }

    LaunchedEffect(selectedTab, sprintActive, sprintIdx, sprintCatIdx, sprintQueue) {
        if (selectedTab == 1 && sprintActive && sprintIdx in sprintQueue.indices) {
            TouchDatasetCollector.startSprintPrompt(sprintQueue[sprintIdx], activeSprintCategory)
        } else {
            TouchDatasetCollector.stopSprint()
        }
    }

    LaunchedEffect(sprintEvent.seq) {
        if (sprintEvent.seq > lastSeenSprintSeq) {
            lastSeenSprintSeq = sprintEvent.seq
            if (sprintActive && sprintQueue.isNotEmpty()) {
                AudioAndHapticFeedbackManager.getInstance().performPreviewTick()
                sprintLastNote = "Записано: «${sprintEvent.recordedWord}» (${sprintEvent.pointsCount} тчк)"
                if (sprintIdx + 1 < sprintQueue.size) {
                    sprintIdx += 1
                    delay(95)
                    sprintText = ""
                } else {
                    val sec = ((System.currentTimeMillis() - sprintStartMs) / 1000L).coerceAtLeast(1L)
                    val wpm = (sprintQueue.size * 60L) / sec
                    TouchDatasetCollector.stopSprint()
                    sprintActive = false
                    delay(95)
                    sprintText = ""
                    importBanner = "Спринт завершён: +${sprintQueue.size} слов в датасет (~$wpm сл/мин)."
                }
            }
        }
    }

    val datasetSavePicker = filePicker { uri ->
        val cr = ctx.getActivity()?.contentResolver ?: ctx.contentResolver
        scope.launch {
            val savedStats = withContext(Dispatchers.IO) {
                cr.openOutputStream(uri)?.use { out ->
                    TouchDatasetCollector.writeExportZipToStream(ctx, out)
                }
            }
            importBanner = if (savedStats != null) {
                "Датасет сохранён: ${savedStats.swipeCount} свайпов и ${savedStats.tapCount} тап-слов (.zip)."
            } else {
                "Не удалось сохранить архив датасета."
            }
        }
    }

    fun refreshAll() {
        if (NeuralImeBridge.isReady()) {
            statsJson = NeuralImeJni.nativeGetStatsJson()
            val rawWords = NeuralImeBridge.getLearnedWordsJson(250)
            learnedWords = runCatching {
                val root = JSONObject(rawWords)
                val arr = root.optJSONArray("learned")
                val list = ArrayList<LearnedWordEntry>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val w = item.optString("w", "").trim()
                        if (w.isNotEmpty()) {
                            list.add(
                                LearnedWordEntry(
                                    word = w,
                                    count = item.optInt("cnt", 0),
                                    shielded = item.optBoolean("shield", false)
                                )
                            )
                        }
                    }
                }
                list
            }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(selectedTab) {
        refreshAll()
    }

    val telegramPicker = filePicker { uri ->
        val cr = ctx.getActivity()?.contentResolver ?: ctx.contentResolver
        isImporting = true
        importBanner = "Анализ истории сообщений на устройстве..."
        scope.launch {
            val resStr = withContext(Dispatchers.IO) {
                cr.openInputStream(uri)?.use { stream ->
                    TelegramStreamingBootstrapper.bootstrapFromStream(stream, minWordFreq = 3)
                } ?: """{"ok":false,"error":"cannot_open_uri"}"""
            }
            isImporting = false
            runCatching {
                val obj = JSONObject(resStr)
                if (obj.optBoolean("ok", false)) {
                    val msgs = obj.optLong("messages", 0)
                    val roots = obj.optInt("roots_learned", 0)
                    val forms = obj.optInt("expanded_forms", 0)
                    val autoNoYo = obj.optBoolean("prefer_e_over_yo", preferEOverYo)
                    preferEOverYo = autoNoYo
                    prefs.edit { putBoolean(NeuralImeBridge.PREF_NEURAL_NO_YO, autoNoYo) }
                    NeuralImeBridge.applyPrefsToNative(ctx)
                    importBanner = "Готово: обработано $msgs сообщений, добавлено $roots слов ($forms форм). Режим «е» вместо «ё»: ${if (autoNoYo) "вкл" else "выкл"}."
                } else {
                    importBanner = "Не удалось прочитать исходящие сообщения из файла (${obj.optString("error")})."
                }
            }.onFailure {
                importBanner = "Результат: $resStr"
            }
            refreshAll()
        }
    }

    val capsuleExportPicker = filePicker { uri ->
        val cr = ctx.getActivity()?.contentResolver ?: ctx.contentResolver
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                val tmp = File(ctx.cacheDir, "export_typeflow_backup.nup")
                tmp.delete()
                val exported = NeuralImeJni.nativeExportMemoryCapsule(tmp.absolutePath)
                if (!exported || !tmp.isFile) return@withContext false
                val copied = cr.openOutputStream(uri)?.use { out ->
                    tmp.inputStream().use { inp -> inp.copyTo(out) }
                    true
                } ?: false
                tmp.delete()
                copied
            }
            importBanner = if (ok) {
                "Резервная копия личного словаря и профиля набора успешно сохранена."
            } else {
                "Не удалось сохранить резервную копию."
            }
            refreshAll()
        }
    }

    val capsuleImportPicker = filePicker { uri ->
        val cr = ctx.getActivity()?.contentResolver ?: ctx.contentResolver
        isImporting = true
        importBanner = "Восстановление личного словаря..."
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                val tmp = File(ctx.cacheDir, "import_typeflow_backup.nup")
                tmp.delete()
                val copied = cr.openInputStream(uri)?.use { inp ->
                    tmp.outputStream().use { out -> inp.copyTo(out) }
                    true
                } ?: false
                if (!copied || !tmp.isFile) return@withContext false
                val merged = NeuralImeJni.nativeImportMemoryCapsule(tmp.absolutePath, true)
                tmp.delete()
                merged
            }
            isImporting = false
            refreshAll()
            importBanner = if (ok) {
                "Резервная копия объединена с текущим личным словарём."
            } else {
                "Не удалось прочитать файл резервной копии."
            }
        }
    }

    val statsObj = remember(statsJson) { runCatching { JSONObject(statsJson) }.getOrNull() }
    val ready = statsObj?.optBoolean("initialized", false) == true
    val totalWords = statsObj?.optInt("total_lexicon_words", 983938) ?: 983938
    val userRoots = statsObj?.optInt("user_roots_learned", 0) ?: 0
    val userForms = statsObj?.optInt("user_wordforms", 0) ?: 0
    val tttSteps = statsObj?.optInt("ttt_updates", 0) ?: 0
    val adaloraSteps = statsObj?.optInt("adalora_updates", 0) ?: 0
    val swipeAdaloraSteps = statsObj?.optInt("swipe_adalora_updates", 0) ?: 0
    val motorTttSteps = statsObj?.optInt("motor_ttt_updates", 0) ?: 0
    val shieldedCnt = statsObj?.optInt("shielded_words", 0) ?: 0
    val driftDx = statsObj?.optDouble("ru_drift_dx", 0.0) ?: 0.0
    val driftDy = statsObj?.optDouble("ru_drift_dy", 0.0) ?: 0.0
    val bootMsgs = statsObj?.optLong("bootstrapped_messages", 0L) ?: 0L

    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = "Умный ввод и словарь",
        settings = emptyList()
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                // Clean fixed top segmented switcher — never floats over or obscures scrolled content!
                Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    SegmentedTabsBar(
                        tabs = listOf("Набор и оформление", "Личный словарь ($userRoots)"),
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it }
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 28.dp)
                ) {
                    if (selectedTab == 0) {
                        // Quick Test Field Card
                        OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Поле быстрой проверки", fontWeight = FontWeight.SemiBold)
                                OutlinedTextField(
                                    value = sandboxText,
                                    onValueChange = { sandboxText = it },
                                    shape = RoundedCornerShape(16.dp),
                                    placeholder = { Text("Проверьте автозамену, свайпы и буфер обмена...") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        // Autocorrect Accuracy
                        PreferenceCategory("Точность автозамены")
                        OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SegmentedTabsBar(
                                    tabs = listOf("Бережная", "Баланс", "Активная"),
                                    selectedIndex = autocorrectMode,
                                    onSelect = { mVal ->
                                        autocorrectMode = mVal
                                        prefs.edit { putInt(NeuralImeBridge.PREF_NEURAL_AUTOCORRECT_MODE, mVal) }
                                        NeuralImeBridge.applyPrefsToNative(ctx)
                                        AudioAndHapticFeedbackManager.getInstance().performPreviewTick()
                                    }
                                )
                                Text(
                                    when (autocorrectMode) {
                                        0 -> "Исправляет только явные промахи по соседним клавишам и частые склейки — максимум свободы для редких слов."
                                        2 -> "Активно исправляет далёкие опечатки, орфографию и согласование слов по контексту фразы."
                                        else -> "Сбалансированный режим: исправляет опечатки, склейки и контекстные описки, сохраняя ваш привычный словарь."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Appearance & Tactile Response
                        PreferenceCategory("Оформление и отклик")
                        OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Палитра клавиатуры", fontWeight = FontWeight.Medium)
                                val themeIdx = when (activeNightTheme) {
                                    KeyboardTheme.THEME_SAMSUNG_ONEUI_DARK -> 0
                                    KeyboardTheme.THEME_DYNAMIC -> 1
                                    else -> 2
                                }
                                SegmentedTabsBar(
                                    tabs = listOf("Графит", "Системная", "Обсидиан"),
                                    selectedIndex = themeIdx,
                                    onSelect = { idx ->
                                        when (idx) {
                                            0 -> {
                                                activeNightTheme = KeyboardTheme.THEME_SAMSUNG_ONEUI_DARK
                                                prefs.edit {
                                                    putString(Settings.PREF_THEME_STYLE, KeyboardTheme.STYLE_ROUNDED)
                                                    putString(Settings.PREF_ICON_STYLE, KeyboardTheme.STYLE_ROUNDED)
                                                    putBoolean(Settings.PREF_THEME_KEY_BORDERS, true)
                                                    putString(Settings.PREF_THEME_COLORS, KeyboardTheme.THEME_SAMSUNG_ONEUI_LIGHT)
                                                    putString(Settings.PREF_THEME_COLORS_NIGHT, KeyboardTheme.THEME_SAMSUNG_ONEUI_DARK)
                                                }
                                            }
                                            1 -> {
                                                activeNightTheme = KeyboardTheme.THEME_DYNAMIC
                                                prefs.edit {
                                                    putString(Settings.PREF_THEME_STYLE, KeyboardTheme.STYLE_ROUNDED)
                                                    putString(Settings.PREF_ICON_STYLE, KeyboardTheme.STYLE_ROUNDED)
                                                    putBoolean(Settings.PREF_THEME_KEY_BORDERS, true)
                                                    putString(Settings.PREF_THEME_COLORS, KeyboardTheme.THEME_DYNAMIC)
                                                    putString(Settings.PREF_THEME_COLORS_NIGHT, KeyboardTheme.THEME_DYNAMIC)
                                                }
                                            }
                                            else -> {
                                                activeNightTheme = KeyboardTheme.THEME_NEURAL_OBSIDIAN
                                                prefs.edit {
                                                    putString(Settings.PREF_THEME_STYLE, KeyboardTheme.STYLE_ROUNDED)
                                                    putString(Settings.PREF_ICON_STYLE, KeyboardTheme.STYLE_ROUNDED)
                                                    putBoolean(Settings.PREF_THEME_KEY_BORDERS, true)
                                                    putString(Settings.PREF_THEME_COLORS, KeyboardTheme.THEME_NEURAL_FROST)
                                                    putString(Settings.PREF_THEME_COLORS_NIGHT, KeyboardTheme.THEME_NEURAL_OBSIDIAN)
                                                }
                                            }
                                        }
                                        KeyboardSwitcher.getInstance().setThemeNeedsReload()
                                        AudioAndHapticFeedbackManager.getInstance().performPreviewTick()
                                    }
                                )
                            }

                            OneUiInsetDivider()
                            SwitchRow(
                                title = "Чистые клавиши без мелких спецсимволов",
                                subtitle = "Показывать на русских буквах только «Ё» и «Ъ» (все символы по-прежнему доступны удержанием)",
                                checked = cleanKeyHints
                            ) { v ->
                                cleanKeyHints = v
                                prefs.edit { putBoolean("typeflow_clean_key_hints", v) }
                                KeyboardSwitcher.getInstance().setThemeNeedsReload()
                            }

                            OneUiInsetDivider()
                            SwitchRow(
                                title = "Удаление целыми словами",
                                subtitle = "Свайп влево от клавиши ⌫ выделяет и удаляет слова целиком",
                                checked = wordSwipeDelete
                            ) { v ->
                                wordSwipeDelete = v
                                prefs.edit { putInt(Settings.PREF_DELETE_SWIPE, if (v) 2 else 1) }
                            }

                            OneUiInsetDivider()
                            Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                PillSlider(
                                    label = "Нижний отступ клавиатуры",
                                    valueText = "${(bottomPadScale * 100).toInt()}%",
                                    value = bottomPadScale,
                                    valueRange = 0.5f..1.8f,
                                    onValueChange = { bottomPadScale = it },
                                    onValueChangeFinished = {
                                        prefs.edit { putFloat(bottomPaddingPrefKey, bottomPadScale) }
                                        KeyboardSwitcher.getInstance().setThemeNeedsReload()
                                    }
                                )
                            }

                            OneUiInsetDivider()
                            SwitchRow(
                                title = "Тактильный виброотклик клавиш",
                                subtitle = "Короткий чёткий отклик при нажатии (включая беззвучный режим)",
                                checked = vibrateOn
                            ) { v ->
                                vibrateOn = v
                                prefs.edit {
                                    putBoolean(Settings.PREF_VIBRATE_ON, v)
                                    putBoolean(Settings.PREF_VIBRATE_IN_DND_MODE, v)
                                }
                                if (v) AudioAndHapticFeedbackManager.getInstance().performPreviewTick()
                            }
                            if (vibrateOn) {
                                Column(modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 14.dp)) {
                                    PillSlider(
                                        label = "Сила отклика",
                                        valueText = "${vibrateMs.toInt()} мс",
                                        value = vibrateMs,
                                        valueRange = 5f..55f,
                                        onValueChange = { vibrateMs = it },
                                        onValueChangeFinished = {
                                            val ms = vibrateMs.toInt()
                                            prefs.edit { putInt(Settings.PREF_VIBRATION_DURATION_SETTINGS, ms) }
                                            AudioAndHapticFeedbackManager.getInstance().vibrate(ms.toLong())
                                        }
                                    )
                                }
                            }
                        }

                        // Smart Typing Rules
                        PreferenceCategory("Правила умного ввода")
                        OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            SwitchRow(
                                title = "Контекстная автозамена и непрерывный ввод",
                                subtitle = "Исправляет опечатки, склейки и согласование по смыслу предложения",
                                checked = neuralEnabled
                            ) { v ->
                                neuralEnabled = v
                                prefs.edit { putBoolean(NeuralImeBridge.PREF_NEURAL_ENABLED, v) }
                                NeuralImeBridge.applyPrefsToNative(ctx)
                            }
                            OneUiInsetDivider()
                            SwitchRow(
                                title = "Адаптация к вашей манере письма",
                                subtitle = "Запоминает ваш словарь и хват клавиш; автоматически отключается в режиме Инкогнито",
                                checked = tttLearning
                            ) { v ->
                                tttLearning = v
                                prefs.edit { putBoolean(NeuralImeBridge.PREF_NEURAL_TTT_LEARNING, v) }
                                NeuralImeBridge.applyPrefsToNative(ctx)
                            }
                            OneUiInsetDivider()
                            SwitchRow(
                                title = "Писать «е» вместо «ё»",
                                subtitle = "Приводит «ещё → еще», «всё → все» к привычному разговорному виду",
                                checked = preferEOverYo
                            ) { v ->
                                preferEOverYo = v
                                prefs.edit { putBoolean(NeuralImeBridge.PREF_NEURAL_NO_YO, v) }
                                NeuralImeBridge.applyPrefsToNative(ctx)
                            }
                            OneUiInsetDivider()
                            SwitchRow(
                                title = "Беречь новые слова и разговорные эмоции",
                                subtitle = "Не заменяет аккуратно набранные новые имена, термины и «ахахах» при нажатии пробела",
                                checked = abstentionGate
                            ) { v ->
                                abstentionGate = v
                                prefs.edit { putBoolean(NeuralImeBridge.PREF_NEURAL_ABSTENTION_GATE, v) }
                                NeuralImeBridge.applyPrefsToNative(ctx)
                            }
                            OneUiInsetDivider()
                            SwitchRow(
                                title = "Исправлять забытую раскладку (RU ↔ EN)",
                                subtitle = "Переводит «ghbdtn → привет» и «руддщ → hello» без смены языка",
                                checked = dualLayout
                            ) { v ->
                                dualLayout = v
                                prefs.edit { putBoolean(NeuralImeBridge.PREF_NEURAL_DUAL_LAYOUT, v) }
                                NeuralImeBridge.applyPrefsToNative(ctx)
                            }
                        }

                        // Collapsible Diagnostics Card at very bottom (hidden from normal view)
                        PreferenceCategory("Сведения о словаре")
                        OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = if (ready) "Словарь активен: %,d словоформ (RU + EN)".format(Locale("ru"), totalWords) else "Загрузка словаря...",
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Личных слов: $userRoots ($userForms форм) · Защищено от автозамены: $shieldedCnt",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (showDiagnostics) {
                                    Spacer(Modifier.height(4.dp))
                                    Text("Шагов адаптации текста: $adaloraSteps · Свайпов: $swipeAdaloraSteps · Контекст: $tttSteps", style = MaterialTheme.typography.bodySmall)
                                    Text("Калибровка касаний: $motorTttSteps слов (смещение ${"%.3f".format(driftDx)}, ${"%.3f".format(driftDy)})", style = MaterialTheme.typography.bodySmall)
                                    if (bootMsgs > 0) {
                                        Text("Обработано сообщений при импорте истории: $bootMsgs", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                TextButton(onClick = { showDiagnostics = !showDiagnostics }) {
                                    Text(if (showDiagnostics) "Скрыть подробности" else "Подробная диагностика")
                                }
                            }
                        }
                    } else {
                        // TAB 1: Personal Dictionary, Protected Words, Backup & Chat Import
                        PreferenceCategory("Добавить слово в личный словарь")
                        OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    "Слово сразу станет доступно для подсказок и свайпов (включая русские падежи).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedTextField(
                                    value = newWordInput,
                                    onValueChange = { newWordInput = it },
                                    shape = RoundedCornerShape(16.dp),
                                    label = { Text("Новое слово или фамилия") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(checked = newWordShield, onCheckedChange = { newWordShield = it })
                                        Text("Не исправлять автоматически", style = MaterialTheme.typography.bodyMedium)
                                    }
                                    Button(
                                        enabled = ready && newWordInput.trim().length >= 2,
                                        shape = RoundedCornerShape(16.dp),
                                        onClick = {
                                            val clean = newWordInput.trim()
                                            if (NeuralImeBridge.addUserWord(clean, newWordShield)) {
                                                newWordInput = ""
                                                importBanner = if (newWordShield) "Добавлено без автозамены: «$clean»" else "Добавлено в словарь: «$clean»"
                                                refreshAll()
                                            }
                                        }
                                    ) {
                                        Text("Добавить")
                                    }
                                }
                            }
                        }

                        PreferenceCategory("Ваши слова (${learnedWords.size})")
                        OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    shape = RoundedCornerShape(16.dp),
                                    label = { Text("Поиск по личному словарю...") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                val q = searchQuery.trim().lowercase(Locale.ROOT)
                                val filtered = remember(learnedWords, q) {
                                    if (q.isEmpty()) learnedWords.take(60)
                                    else learnedWords.filter { it.word.lowercase(Locale.ROOT).contains(q) }.take(80)
                                }
                                if (filtered.isEmpty()) {
                                    Text(
                                        if (q.isEmpty()) "Личный словарь пока пуст — новые слова запоминаются по мере общения."
                                        else "Ничего не найдено по запросу «$q».",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    filtered.forEachIndexed { idx, entry ->
                                        if (idx > 0) {
                                            OneUiInsetDivider()
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = entry.word,
                                                    fontWeight = if (entry.shielded) FontWeight.SemiBold else FontWeight.Medium
                                                )
                                                val meta = buildString {
                                                    append(if (entry.shielded) "Не исправлять" else "В словаре")
                                                    if (entry.count > 0) append(" · ×${entry.count}")
                                                }
                                                Text(
                                                    meta,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (entry.shielded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                OutlinedButton(
                                                    shape = RoundedCornerShape(14.dp),
                                                    onClick = {
                                                        NeuralImeBridge.addUserWord(entry.word, !entry.shielded)
                                                        refreshAll()
                                                    }
                                                ) {
                                                    Text(if (entry.shielded) "Обычное" else "Защитить")
                                                }
                                                OutlinedButton(
                                                    shape = RoundedCornerShape(14.dp),
                                                    onClick = {
                                                        NeuralImeBridge.removeUserWord(entry.word)
                                                        refreshAll()
                                                    }
                                                ) {
                                                    Text("✕")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        PreferenceCategory("Резервная копия и быстрая настройка")
                        OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Резервная копия профиля", fontWeight = FontWeight.Medium)
                                Text(
                                    "При обновлении приложения словарь сохраняется автоматически. Для переноса на другое устройство сохраните файл копии.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        enabled = ready && !isImporting,
                                        shape = RoundedCornerShape(16.dp),
                                        onClick = {
                                            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                                                .addCategory(Intent.CATEGORY_OPENABLE)
                                                .setType("application/octet-stream")
                                                .putExtra(Intent.EXTRA_TITLE, "typeflow_dictionary_backup.nup")
                                            capsuleExportPicker.launch(intent)
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Сохранить")
                                    }
                                    OutlinedButton(
                                        enabled = ready && !isImporting,
                                        shape = RoundedCornerShape(16.dp),
                                        onClick = {
                                            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                                                .addCategory(Intent.CATEGORY_OPENABLE)
                                                .setType("*/*")
                                            capsuleImportPicker.launch(intent)
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Восстановить")
                                    }
                                }
                            }
                            OneUiInsetDivider()
                            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Обучение по экспорту чатов Telegram (result.json)", fontWeight = FontWeight.Medium)
                                Text(
                                    "Выполняется полностью офлайн на вашем телефоне без доступа к интернету.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    enabled = ready && !isImporting,
                                    shape = RoundedCornerShape(16.dp),
                                    onClick = {
                                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                                            .addCategory(Intent.CATEGORY_OPENABLE)
                                            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/*", "application/octet-stream"))
                                            .setType("*/*")
                                        telegramPicker.launch(intent)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(if (isImporting) "Обработка..." else "Выбрать файл result.json")
                                }
                            }
                        }

                        if (importBanner.isNotEmpty()) {
                            OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                                Text(importBanner, modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                            }
                        }

                        // Opt-in Touch Trajectory Dataset Collector & 30-Word Sprint
                        PreferenceCategory("Сбор датасета движений (Opt-in)")
                        OneUiFocusCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            SwitchRow(
                                title = "Фоновый сбор траекторий свайпов и тапов",
                                subtitle = "Пишет только отдельные слова без контекста фразы и перемешивает порядок при выгрузке. Пароли, цифры, ссылки, Инкогнито и удалённые через ⌫ слова исключаются.",
                                checked = datasetOptIn
                            ) { v ->
                                datasetOptIn = v
                                TouchDatasetCollector.setOptInEnabled(ctx, v)
                                AudioAndHapticFeedbackManager.getInstance().performPreviewTick()
                            }

                            OneUiInsetDivider()
                            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "Собрано в буфере: ${datasetStats.totalCount} слов (свайпы: ${datasetStats.swipeCount} · тапы: ${datasetStats.tapCount})",
                                    fontWeight = FontWeight.Medium
                                )
                                if (datasetStats.sprintCount > 0) {
                                    Text(
                                        text = "Из них в спринт-тренажёре: ${datasetStats.sprintCount} · сеток клавиш: ${datasetStats.layoutCount}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                SegmentedTabsBar(
                                    tabs = listOf("Свайпы RU", "Сленг и IT", "Тапы + пробел"),
                                    selectedIndex = sprintCatIdx,
                                    onSelect = { idx ->
                                        sprintCatIdx = idx
                                        if (sprintActive) {
                                            val bank = if (idx == 1) TouchDatasetCollector.SPRINT_WORDS_SLANG_RU else TouchDatasetCollector.SPRINT_WORDS_SWIPE_RU
                                            sprintQueue = bank.shuffled().take(30)
                                            sprintIdx = 0
                                            sprintText = ""
                                            sprintLastNote = ""
                                            sprintStartMs = System.currentTimeMillis()
                                        }
                                    }
                                )

                                if (!sprintActive) {
                                    OutlinedButton(
                                        shape = RoundedCornerShape(16.dp),
                                        onClick = {
                                            val bank = if (sprintCatIdx == 1) TouchDatasetCollector.SPRINT_WORDS_SLANG_RU else TouchDatasetCollector.SPRINT_WORDS_SWIPE_RU
                                            sprintQueue = bank.shuffled().take(30)
                                            sprintIdx = 0
                                            sprintText = ""
                                            sprintLastNote = ""
                                            sprintStartMs = System.currentTimeMillis()
                                            lastSeenSprintSeq = sprintEvent.seq
                                            sprintActive = true
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Тренажёр: Спринт 30 слов")
                                    }
                                } else {
                                    val promptWord = sprintQueue.getOrNull(sprintIdx) ?: ""
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = if (sprintCatIdx == 2) "Наберите и нажмите пробел:" else "Проведите свайпом слово:",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Text(
                                                    text = "${sprintIdx + 1} / ${sprintQueue.size}",
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            Text(
                                                text = promptWord,
                                                fontSize = 23.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            OutlinedTextField(
                                                value = sprintText,
                                                onValueChange = { sprintText = it },
                                                singleLine = true,
                                                shape = RoundedCornerShape(14.dp),
                                                placeholder = {
                                                    Text(if (sprintCatIdx == 2) "Быстро двумя пальцами + пробел..." else "Свайпните слово без пробела...")
                                                },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .focusRequester(sprintFocusRequester)
                                            )
                                            LaunchedEffect(sprintActive) {
                                                if (sprintActive) {
                                                    delay(80)
                                                    runCatching { sprintFocusRequester.requestFocus() }
                                                }
                                            }
                                            if (sprintLastNote.isNotEmpty()) {
                                                Text(
                                                    text = sprintLastNote,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                TextButton(
                                                    enabled = sprintIdx > 0,
                                                    onClick = {
                                                        TouchDatasetCollector.undoLastSprintRecord()
                                                        sprintIdx = (sprintIdx - 1).coerceAtLeast(0)
                                                        sprintText = ""
                                                        sprintLastNote = "Предыдущее слово отменено — повторите"
                                                    }
                                                ) {
                                                    Text("↺ Повтор пред.")
                                                }
                                                TextButton(
                                                    onClick = {
                                                        if (sprintIdx + 1 < sprintQueue.size) {
                                                            sprintIdx += 1
                                                            sprintText = ""
                                                        } else {
                                                            TouchDatasetCollector.stopSprint()
                                                            sprintActive = false
                                                            sprintText = ""
                                                        }
                                                    }
                                                ) {
                                                    Text("Пропустить →")
                                                }
                                                TextButton(
                                                    onClick = {
                                                        TouchDatasetCollector.stopSprint()
                                                        sprintActive = false
                                                        sprintText = ""
                                                    }
                                                ) {
                                                    Text("Стоп")
                                                }
                                            }
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        enabled = datasetStats.totalCount > 0,
                                        shape = RoundedCornerShape(16.dp),
                                        onClick = {
                                            scope.launch {
                                                val uri = withContext(Dispatchers.IO) {
                                                    TouchDatasetCollector.buildShareableZipUri(ctx)
                                                }
                                                if (uri != null) {
                                                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                                        type = "application/zip"
                                                        putExtra(Intent.EXTRA_STREAM, uri)
                                                        putExtra(Intent.EXTRA_SUBJECT, "TypeFlow Touch Dataset (${datasetStats.totalCount} words)")
                                                        clipData = ClipData.newRawUri("TypeFlow Dataset", uri)
                                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                    }
                                                    val chooser = Intent.createChooser(sendIntent, "Отправить датасет TypeFlow").apply {
                                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                        if (ctx.getActivity() == null) {
                                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                        }
                                                    }
                                                    runCatching { (ctx.getActivity() ?: ctx).startActivity(chooser) }
                                                } else {
                                                    importBanner = "Не удалось подготовить .zip архив датасета."
                                                }
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Поделиться .zip")
                                    }
                                    OutlinedButton(
                                        enabled = datasetStats.totalCount > 0,
                                        shape = RoundedCornerShape(16.dp),
                                        onClick = {
                                            val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                                            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                                                .addCategory(Intent.CATEGORY_OPENABLE)
                                                .setType("application/zip")
                                                .putExtra(Intent.EXTRA_TITLE, "typeflow_touch_dataset_$stamp.zip")
                                            datasetSavePicker.launch(intent)
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("В файлы")
                                    }
                                }

                                if (datasetStats.totalCount > 0) {
                                    if (!confirmClearDataset) {
                                        TextButton(
                                            onClick = { confirmClearDataset = true },
                                            modifier = Modifier.align(Alignment.End)
                                        ) {
                                            Text("Очистить буфер датасета")
                                        }
                                    } else {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            TextButton(onClick = { confirmClearDataset = false }) {
                                                Text("Отмена")
                                            }
                                            TextButton(
                                                onClick = {
                                                    TouchDatasetCollector.clearAll(ctx)
                                                    confirmClearDataset = false
                                                    importBanner = "Буфер собранных траекторий очищен."
                                                }
                                            ) {
                                                Text("Подтвердить очистку", color = MaterialTheme.colorScheme.error)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            enabled = ready,
                            shape = RoundedCornerShape(18.dp),
                            onClick = {
                                NeuralImeJni.nativeResetPersonalMemory()
                                importBanner = "Личный словарь и индивидуальная адаптация очищены."
                                refreshAll()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                        ) {
                            Text("Очистить личный словарь")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PillSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.001f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0.06f, 1f)
    val trackShape = RoundedCornerShape(16.dp)
    val isDark = MaterialTheme.colorScheme.surfaceContainer.luminance() < 0.4f
    val trackBg = if (isDark) Color(0xFF2A2C34) else Color(0xFFE6E9F1)
    val fillCol = Color(0xFF4A82F0)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(valueText, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(trackShape)
                    .background(trackBg, trackShape)
                    .border(
                        0.75.dp,
                        if (isDark) Color.White.copy(alpha = 0.08f) else Color(0x16141E3C),
                        trackShape
                    )
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fraction)
                        .clip(trackShape)
                        .background(fillCol, trackShape),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    Box(
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .width(3.5.dp)
                            .height(14.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White.copy(alpha = 0.9f))
                    )
                }
            }
            Slider(
                value = value,
                onValueChange = onValueChange,
                onValueChangeFinished = onValueChangeFinished,
                valueRange = valueRange,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0f)
            )
        }
    }
}

@Composable
private fun SegmentedTabsBar(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            tabs.forEachIndexed { idx, label ->
                val selected = idx == selectedIndex
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) Color(0xFF4A82F0) else Color.Transparent,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelect(idx) }
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 9.dp, horizontal = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 14.dp)) {
            Text(text = title, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
