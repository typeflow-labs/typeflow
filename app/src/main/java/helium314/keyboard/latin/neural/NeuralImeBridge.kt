// SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
package helium314.keyboard.latin.neural

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.KeyboardTheme
import helium314.keyboard.keyboard.PointerTracker
import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.NgramContext
import helium314.keyboard.latin.common.ComposedData
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.addPinnedKey
import helium314.keyboard.latin.utils.locale
import helium314.keyboard.latin.utils.removePinnedKey
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.neuralime.NeuralImeJni
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * High-speed bridge connecting HeliBoard's IME pipeline (`DictionaryFacilitatorImpl`, `Suggest`, `LatinIME`)
 * to `libjni_neuralime.so` (`Liquid CfC` Swipe + `17M INT8 ContextLM` + `Titans-TTT` + `Slang Paradigm Expander`).
 */
object NeuralImeBridge {
    private const val TAG = "NeuralImeBridge"

    const val PREF_NEURAL_ENABLED = "neural_ime_enabled"
    const val PREF_NEURAL_NO_YO = "neural_ime_prefer_e_over_yo"
    const val PREF_NEURAL_ABSTENTION_GATE = "neural_ime_abstention_gate"
    const val PREF_NEURAL_TTT_LEARNING = "neural_ime_ttt_learning"
    const val PREF_NEURAL_DUAL_LAYOUT = "neural_ime_dual_layout"
    const val PREF_NEURAL_AUTOCORRECT_MODE = "neural_ime_autocorrect_mode"
    private const val PREF_UI_POLISH_MIGRATION_VERSION = "neural_ime_ui_polish_version"
    private const val CURRENT_UI_POLISH_VERSION = 12
    const val MIN_CAPSULE_HEADER_BYTES = 17L
    private val VALID_CAPSULE_MAGICS = setOf("NUP4", "NUP5", "NUP6")

    data class PackedLiveLayout(
        val lang: String,
        val kbWidth: Float,
        val kbHeight: Float,
        val codes: IntArray,
        val cx: FloatArray,
        val cy: FloatArray,
        val rx: FloatArray,
        val ry: FloatArray,
        val numKeys: Int
    )

    internal interface NativeBackend {
        fun isAvailableAndReady(): Boolean
        fun setPolicyFlags(preferEOverYo: Boolean, abstentionGate: Boolean, tttEnabled: Boolean, dualLayout: Boolean)
        fun setAutocorrectMode(mode: Int)
        fun setIncognitoMode(incognito: Boolean)
        fun setAppPackage(packageName: String)
        fun updateLayout(
            lang: String,
            kbWidth: Float,
            kbHeight: Float,
            codes: IntArray,
            cx: FloatArray,
            cy: FloatArray,
            rx: FloatArray,
            ry: FloatArray,
            numKeys: Int
        )
        fun decodeSwipe(xs: IntArray, ys: IntArray, ts: IntArray, numPoints: Int, contextText: String): Array<String>
        fun decodeTaps(
            xs: IntArray?,
            ys: IntArray?,
            ts: IntArray?,
            numTaps: Int,
            typedWord: String,
            contextText: String
        ): Array<String>
        fun onWordCommitted(word: String, contextText: String, tapXs: IntArray?, tapYs: IntArray?, numTaps: Int)
        fun onBackspaceUnlearn(cancelledWord: String)
        fun revertAutocorrectAndShield(origWord: String, correctedWord: String)
        fun consumeLearningEvent(): String
        fun addUserWord(word: String, addShield: Boolean): Boolean
        fun removeUserWord(word: String): Boolean
        fun getLearnedWordsJson(maxItems: Int): String
        fun exportMemoryCapsule(dstPath: String): Boolean
        fun importMemoryCapsule(srcPath: String, merge: Boolean): Boolean
    }

    private object JniNativeBackend : NativeBackend {
        override fun isAvailableAndReady(): Boolean =
            NeuralImeJni.isLibraryLoaded && runCatching { NeuralImeJni.nativeIsReady() }.getOrDefault(false)

        override fun setPolicyFlags(
            preferEOverYo: Boolean,
            abstentionGate: Boolean,
            tttEnabled: Boolean,
            dualLayout: Boolean
        ) = NeuralImeJni.nativeSetPolicyFlags(preferEOverYo, abstentionGate, tttEnabled, dualLayout)

        override fun setAutocorrectMode(mode: Int) = NeuralImeJni.nativeSetAutocorrectMode(mode)
        override fun setIncognitoMode(incognito: Boolean) = NeuralImeJni.nativeSetIncognitoMode(incognito)
        override fun setAppPackage(packageName: String) = NeuralImeJni.nativeSetAppPackage(packageName)

        override fun updateLayout(
            lang: String,
            kbWidth: Float,
            kbHeight: Float,
            codes: IntArray,
            cx: FloatArray,
            cy: FloatArray,
            rx: FloatArray,
            ry: FloatArray,
            numKeys: Int
        ) = NeuralImeJni.nativeUpdateLayout(lang, kbWidth, kbHeight, codes, cx, cy, rx, ry, numKeys)

        override fun decodeSwipe(xs: IntArray, ys: IntArray, ts: IntArray, numPoints: Int, contextText: String): Array<String> =
            NeuralImeJni.nativeDecodeSwipe(xs, ys, ts, numPoints, contextText)

        override fun decodeTaps(
            xs: IntArray?,
            ys: IntArray?,
            ts: IntArray?,
            numTaps: Int,
            typedWord: String,
            contextText: String
        ): Array<String> = NeuralImeJni.nativeDecodeTaps(xs, ys, ts, numTaps, typedWord, contextText)

        override fun onWordCommitted(word: String, contextText: String, tapXs: IntArray?, tapYs: IntArray?, numTaps: Int) =
            NeuralImeJni.nativeOnWordCommitted(word, contextText, tapXs, tapYs, numTaps)

        override fun onBackspaceUnlearn(cancelledWord: String) = NeuralImeJni.nativeOnBackspaceUnlearn(cancelledWord)

        override fun revertAutocorrectAndShield(origWord: String, correctedWord: String) =
            NeuralImeJni.nativeRevertAutocorrectAndShield(origWord, correctedWord)

        override fun consumeLearningEvent(): String = NeuralImeJni.nativeConsumeLearningEvent()
        override fun addUserWord(word: String, addShield: Boolean): Boolean = NeuralImeJni.nativeAddUserWord(word, addShield)
        override fun removeUserWord(word: String): Boolean = NeuralImeJni.nativeRemoveUserWord(word)
        override fun getLearnedWordsJson(maxItems: Int): String = NeuralImeJni.nativeGetLearnedWordsJson(maxItems)
        override fun exportMemoryCapsule(dstPath: String): Boolean = NeuralImeJni.nativeExportMemoryCapsule(dstPath)
        override fun importMemoryCapsule(srcPath: String, merge: Boolean): Boolean =
            NeuralImeJni.nativeImportMemoryCapsule(srcPath, merge)
    }

    @Volatile
    internal var backendOverride: NativeBackend? = null
    @Volatile
    internal var runCommitsInlineForTests: Boolean = false

    private fun backend(): NativeBackend = backendOverride ?: JniNativeBackend

    private val initStarted = AtomicBoolean(false)
    @Volatile
    private var neuralMasterEnabled: Boolean = true
    @Volatile
    private var learningFrozenByPrivacy: Boolean = false
    @Volatile
    private var lastSyncedKeyboardHash: Int = 0
    @Volatile
    private var lastTapXs: IntArray? = null
    @Volatile
    private var lastTapYs: IntArray? = null
    @Volatile
    private var lastTapTs: IntArray? = null
    @Volatile
    private var lastTapCount: Int = 0

    internal fun clearTapHistoryBuffer() {
        lastTapCount = 0
        lastTapXs = null
        lastTapYs = null
        lastTapTs = null
    }

    internal fun pendingTapBufferCount(): Int = lastTapCount
    internal fun resetSyncedLayoutCache() {
        lastSyncedKeyboardHash = 0
    }

    private val neuralDictRu = object : Dictionary(Dictionary.TYPE_MAIN, Locale("ru")) {
        override fun getSuggestions(
            composedData: ComposedData?,
            ngramContext: NgramContext?,
            proximityInfoHandle: Long,
            settingsValuesForSuggestion: helium314.keyboard.latin.settings.SettingsValuesForSuggestion?,
            sessionId: Int,
            weightForLocale: Float,
            inOutWeightOfLangModelVsSpatialModel: FloatArray?
        ): ArrayList<SuggestedWordInfo> = ArrayList()

        override fun isInDictionary(word: String?): Boolean = true
    }

    private val neuralDictEn = object : Dictionary(Dictionary.TYPE_MAIN, Locale.ENGLISH) {
        override fun getSuggestions(
            composedData: ComposedData?,
            ngramContext: NgramContext?,
            proximityInfoHandle: Long,
            settingsValuesForSuggestion: helium314.keyboard.latin.settings.SettingsValuesForSuggestion?,
            sessionId: Int,
            weightForLocale: Float,
            inOutWeightOfLangModelVsSpatialModel: FloatArray?
        ): ArrayList<SuggestedWordInfo> = ArrayList()

        override fun isInDictionary(word: String?): Boolean = true
    }

    @JvmStatic
    fun applyModernUiAndHapticsMigration(context: Context) {
        val p = context.prefs()
        if (p.getInt(PREF_UI_POLISH_MIGRATION_VERSION, 0) >= CURRENT_UI_POLISH_VERSION) return
        p.edit {
            putString(Settings.PREF_THEME_STYLE, KeyboardTheme.STYLE_ROUNDED)
            putString(Settings.PREF_ICON_STYLE, KeyboardTheme.STYLE_ROUNDED)
            putBoolean(Settings.PREF_THEME_KEY_BORDERS, true)
            putBoolean(Settings.PREF_ACCENT_SHIFTED_ICON, false)
            putString(Settings.PREF_THEME_COLORS, KeyboardTheme.THEME_SAMSUNG_ONEUI_LIGHT)
            putString(Settings.PREF_THEME_COLORS_NIGHT, KeyboardTheme.THEME_SAMSUNG_ONEUI_DARK)
            putBoolean(Settings.PREF_THEME_DAY_NIGHT, true)
            putBoolean(Settings.PREF_NAVBAR_COLOR, true)
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_SHOW_LANGUAGE_SWITCH_KEY, true)
            putBoolean(Settings.PREF_VIBRATE_ON, true)
            putBoolean(Settings.PREF_VIBRATE_IN_DND_MODE, true)
            putBoolean(Settings.PREF_GESTURE_INPUT, true)
            putBoolean(Settings.PREF_GESTURE_PREVIEW_TRAIL, true)
            putBoolean(Settings.PREF_GESTURE_FLOATING_PREVIEW_TEXT, true)
            putBoolean(Settings.PREF_SHOW_SUGGESTIONS, true)
            putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS, true)
            putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS_EXCEPT_WEB_TEXT, false)
            putBoolean(Settings.PREF_ENABLE_CLIPBOARD_HISTORY, true)
            putBoolean(Settings.PREF_CLIPBOARD_USE_FILES, true)
            putBoolean(Settings.PREF_SUGGEST_CLIPBOARD_CONTENT, true)
            putInt(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME, 120)
            putInt(Settings.PREF_DELETE_SWIPE, 2)
            putFloat(Settings.PREF_FONT_SCALE, 0.94f)
            putFloat(Settings.PREF_HINT_FONT_SCALE, 0.82f)
            if (p.getInt(Settings.PREF_VIBRATION_DURATION_SETTINGS, -1) <= 0) {
                putInt(Settings.PREF_VIBRATION_DURATION_SETTINGS, 20)
            }
            putInt(PREF_UI_POLISH_MIGRATION_VERSION, CURRENT_UI_POLISH_VERSION)
        }
        // Ensure both Russian (`ru`) and English (`en_US`) layouts are active out-of-the-box so `🌐` switches immediately!
        runCatching {
            val allSubs = SubtypeSettings.getAllAvailableSubtypes()
            val ruSub = allSubs.firstOrNull { it.locale().language == "ru" }
            val enSub = allSubs.firstOrNull { it.locale() == Locale.US }
                ?: allSubs.firstOrNull { it.locale().language == "en" }
            if (ruSub != null) SubtypeSettings.addEnabledSubtype(p, ruSub)
            if (enSub != null) SubtypeSettings.addEnabledSubtype(p, enSub)
        }
        // Clean 6-slot full-width circular idle toolbar: Tuning + Emoji + Clipboard + One-Handed + Settings + •••
        runCatching {
            removePinnedKey(p, ToolbarKey.UNDO)
            removePinnedKey(p, ToolbarKey.INCOGNITO)
            addPinnedKey(p, ToolbarKey.EMOJI)
            addPinnedKey(p, ToolbarKey.CLIPBOARD)
            addPinnedKey(p, ToolbarKey.ONE_HANDED)
            addPinnedKey(p, ToolbarKey.SETTINGS)
            KeyboardSwitcher.getInstance().setThemeNeedsReload()
        }
    }

    @JvmStatic
    fun initAsync(context: Context) {
        runCatching { applyModernUiAndHapticsMigration(context) }
        runCatching { TouchDatasetCollector.ensureInitialized(context) }
        if (!NeuralImeJni.isLibraryLoaded) return
        if (!initStarted.compareAndSet(false, true)) return
        val appCtx = context.applicationContext ?: context
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Canonical version-independent profile file so future APK patches never orphan user memory!
                val filesRoot = appCtx.filesDir ?: return@launch
                filesRoot.mkdirs()
                val saveFile = File(filesRoot, "neural_user_profile_live.nup")
                if (!saveFile.exists()) {
                    val legacyCandidates = listOf(
                        File(filesRoot, "neural_user_profile_v5.bin"),
                        File(filesRoot, "neural_user_profile_v4.bin")
                    )
                    val foundLegacy = legacyCandidates.firstOrNull { hasValidMemoryCapsuleMagic(it) }
                    if (foundLegacy != null) {
                        runCatching {
                            foundLegacy.copyTo(saveFile, overwrite = true)
                            Log.i(TAG, "Migrated legacy profile ${foundLegacy.name} -> ${saveFile.name}")
                        }
                    }
                }
                val ok = NeuralImeJni.nativeInitFromAssets(appCtx.assets, saveFile.absolutePath)
                if (ok) {
                    applyPrefsToNative(appCtx)
                    PointerTracker.setMainDictionaryAvailability(true)
                }
                Log.i(TAG, "NeuralImeJni initialized=$ok profile=${saveFile.absolutePath}")
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to initialize NeuralImeBridge", t)
            }
        }
    }

    @JvmStatic
    fun shouldFreezeLearningForEditor(editorInfo: EditorInfo?, incognitoFromSettings: Boolean = false): Boolean {
        if (incognitoFromSettings) return true
        if (editorInfo == null) return false
        val it = editorInfo.inputType
        if (InputTypeUtils.isAnyPasswordInputType(it)) return true
        if ((editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) return true
        val inputClass = it and InputType.TYPE_MASK_CLASS
        if (inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_PHONE ||
            inputClass == InputType.TYPE_CLASS_DATETIME
        ) {
            return true
        }
        return false
    }

    @JvmStatic
    fun isLearningFrozen(): Boolean = learningFrozenByPrivacy

    @JvmStatic
    fun onEditorFocused(editorInfo: EditorInfo?, incognitoFromSettings: Boolean = false) {
        val freeze = shouldFreezeLearningForEditor(editorInfo, incognitoFromSettings)
        syncIncognitoMode(freeze)
        onAppFocused(editorInfo?.packageName)
    }

    @JvmStatic
    fun applyPrefsToNative(context: Context) {
        val p = context.prefs()
        neuralMasterEnabled = p.getBoolean(PREF_NEURAL_ENABLED, true)
        val b = backend()
        if (!b.isAvailableAndReady() || !neuralMasterEnabled) return
        b.setPolicyFlags(
            preferEOverYo = p.getBoolean(PREF_NEURAL_NO_YO, true),
            abstentionGate = p.getBoolean(PREF_NEURAL_ABSTENTION_GATE, true),
            tttEnabled = p.getBoolean(PREF_NEURAL_TTT_LEARNING, true),
            dualLayout = p.getBoolean(PREF_NEURAL_DUAL_LAYOUT, true)
        )
        b.setAutocorrectMode(p.getInt(PREF_NEURAL_AUTOCORRECT_MODE, 1).coerceIn(0, 2))
        runCatching {
            val incog = learningFrozenByPrivacy || (Settings.getValues()?.mIncognitoModeEnabled == true)
            b.setIncognitoMode(incog)
        }
    }

    @JvmStatic
    fun syncIncognitoMode(enabled: Boolean) {
        learningFrozenByPrivacy = enabled
        if (enabled) {
            clearTapHistoryBuffer()
        }
        val b = backend()
        if (!b.isAvailableAndReady()) return
        runCatching { b.setIncognitoMode(enabled) }
    }

    @JvmStatic
    fun consumeLearningEvent(): String {
        if (!isReady()) return ""
        val raw = runCatching { backend().consumeLearningEvent() }.getOrDefault("")
        if (raw.isEmpty()) return ""
        return raw
            .replace("✦", "")
            .replace("✨", "")
            .replace("🛡", "")
            .replace("🗑", "")
            .replace("Иммунитет", "Без автозамены")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    @JvmStatic
    fun revertAutocorrectAndShield(origWord: String, correctedWord: String) {
        clearTapHistoryBuffer()
        if (origWord.isBlank()) return
        runCatching { TouchDatasetCollector.onRevertAutocorrect(origWord, correctedWord) }
        if (!isReady() || learningFrozenByPrivacy) return
        runCatching {
            backend().revertAutocorrectAndShield(origWord.trim(), correctedWord.trim())
        }
    }

    @JvmStatic
    fun addUserWord(word: String, addShield: Boolean): Boolean {
        val b = backend()
        if (!b.isAvailableAndReady() || word.isBlank()) return false
        return runCatching { b.addUserWord(word.trim(), addShield) }.getOrDefault(false)
    }

    @JvmStatic
    fun removeUserWord(word: String): Boolean {
        val b = backend()
        if (!b.isAvailableAndReady() || word.isBlank()) return false
        return runCatching { b.removeUserWord(word.trim()) }.getOrDefault(false)
    }

    @JvmStatic
    fun getLearnedWordsJson(maxItems: Int = 200): String {
        val b = backend()
        if (!b.isAvailableAndReady()) return """{"shielded":[],"learned":[]}"""
        return runCatching { b.getLearnedWordsJson(maxItems) }.getOrDefault("""{"shielded":[],"learned":[]}""")
    }

    @JvmStatic
    fun isValidMemoryCapsuleFilename(filename: String?, allowLegacyBin: Boolean = false): Boolean {
        val clean = filename?.trim() ?: return false
        if (clean.isEmpty() || clean.startsWith('.') || clean.contains("..") ||
            clean.contains('/') || clean.contains('\\') || clean.contains('\u0000')
        ) {
            return false
        }
        val lower = clean.lowercase(Locale.ROOT)
        if (lower.endsWith(".nup") && lower.length > 4) return true
        if (allowLegacyBin && lower.endsWith(".bin") && lower.length > 4) return true
        return false
    }

    @JvmStatic
    fun readMemoryCapsuleMagic(file: File?): String? {
        if (file == null || !file.isFile || file.length() < MIN_CAPSULE_HEADER_BYTES) return null
        return runCatching {
            val hdr = ByteArray(4)
            val read = file.inputStream().use { it.read(hdr) }
            if (read != 4) null else String(hdr, Charsets.US_ASCII)
        }.getOrNull()
    }

    @JvmStatic
    fun hasValidMemoryCapsuleMagic(file: File?): Boolean {
        val magic = readMemoryCapsuleMagic(file) ?: return false
        return magic in VALID_CAPSULE_MAGICS
    }

    @JvmStatic
    fun exportMemoryCapsule(dstFile: File): Boolean {
        if (!isValidMemoryCapsuleFilename(dstFile.name)) return false
        val b = backend()
        if (!b.isAvailableAndReady()) return false
        val ok = runCatching { b.exportMemoryCapsule(dstFile.absolutePath) }.getOrDefault(false)
        return ok && hasValidMemoryCapsuleMagic(dstFile)
    }

    @JvmStatic
    fun importMemoryCapsule(srcFile: File, merge: Boolean = true): Boolean {
        if (!isValidMemoryCapsuleFilename(srcFile.name, allowLegacyBin = false)) return false
        if (!hasValidMemoryCapsuleMagic(srcFile)) return false
        val b = backend()
        if (!b.isAvailableAndReady()) return false
        return runCatching { b.importMemoryCapsule(srcFile.absolutePath, merge) }.getOrDefault(false)
    }

    @JvmStatic
    fun isReady(): Boolean = backend().isAvailableAndReady() && neuralMasterEnabled

    @JvmStatic
    fun isEnabled(context: Context?): Boolean {
        if (!isReady()) return false
        return context?.prefs()?.getBoolean(PREF_NEURAL_ENABLED, true) ?: true
    }

    @JvmStatic
    fun supportsLocale(locale: Locale?): Boolean {
        val lang = locale?.language?.lowercase(Locale.ROOT) ?: return false
        return lang == "ru" || lang == "en"
    }

    @JvmStatic
    fun onAppFocused(packageName: String?) {
        if (!isReady() || packageName.isNullOrBlank()) return
        backend().setAppPackage(packageName)
    }

    @JvmStatic
    fun packLiveLayout(keyboard: Keyboard): PackedLiveLayout? {
        val keys = keyboard.sortedKeys
        val n = keys.size
        if (n <= 0) return null
        val codes = IntArray(n)
        val cx = FloatArray(n)
        val cy = FloatArray(n)
        val rx = FloatArray(n)
        val ry = FloatArray(n)
        for (i in 0 until n) {
            val k = keys[i]
            codes[i] = k.code
            cx[i] = k.x + 0.5f * k.width
            cy[i] = k.y + 0.5f * k.height
            rx[i] = 0.5f * k.width
            ry[i] = 0.5f * k.height
        }
        val lang = keyboard.mId.locale.language.lowercase(Locale.ROOT)
        return PackedLiveLayout(
            lang = lang,
            kbWidth = keyboard.mOccupiedWidth.toFloat(),
            kbHeight = keyboard.mOccupiedHeight.toFloat(),
            codes = codes,
            cx = cx,
            cy = cy,
            rx = rx,
            ry = ry,
            numKeys = n
        )
    }

    @JvmStatic
    @JvmOverloads
    fun setLiveLayout(keyboard: Keyboard, force: Boolean = false): PackedLiveLayout? {
        val kh = System.identityHashCode(keyboard)
        if (!force && kh == lastSyncedKeyboardHash) return null
        val packed = packLiveLayout(keyboard) ?: return null
        val b = backend()
        if (b.isAvailableAndReady()) {
            b.updateLayout(
                packed.lang,
                packed.kbWidth,
                packed.kbHeight,
                packed.codes,
                packed.cx,
                packed.cy,
                packed.rx,
                packed.ry,
                packed.numKeys
            )
        }
        lastSyncedKeyboardHash = kh
        return packed
    }

    private fun syncKeyboardIfNeeded(keyboard: Keyboard) {
        setLiveLayout(keyboard, force = false)
    }

    private fun cleanContextString(ngramContext: NgramContext): String {
        val raw = ngramContext.extractPrevWordsContext()
        return raw.replace(NgramContext.BEGINNING_OF_SENTENCE_TAG, "").trim()
    }

    private fun dictForWord(word: String, fallbackLocale: Locale): Dictionary {
        for (ch in word) {
            if (ch in 'а'..'я' || ch in 'А'..'Я' || ch == 'ё' || ch == 'Ё') return neuralDictRu
            if (ch in 'a'..'z' || ch in 'A'..'Z') return neuralDictEn
        }
        return if (fallbackLocale.language == "ru") neuralDictRu else neuralDictEn
    }

    @JvmStatic
    @JvmOverloads
    fun getSuggestions(
        composedData: ComposedData,
        ngramContext: NgramContext,
        keyboard: Keyboard,
        inputStyle: InputStyle = InputStyle.TYPING
    ): List<SuggestedWordInfo> {
        if (!isReady() || !supportsLocale(keyboard.mId.locale)) return emptyList()
        syncKeyboardIfNeeded(keyboard)
        val ctxText = cleanContextString(ngramContext)
        val ip = composedData.mInputPointers
        val nPts = ip.pointerSize
        val locale = keyboard.mId.locale

        if (composedData.mIsBatchMode) {
            lastTapCount = 0
            if (nPts < 2) return emptyList()
            val words = backend().decodeSwipe(ip.xCoordinates, ip.yCoordinates, ip.times, nPts, ctxText)
            if (inputStyle == InputStyle.TAIL_BATCH) {
                val topDecoded = words.firstOrNull { it.isNotEmpty() } ?: ""
                runCatching {
                    TouchDatasetCollector.onTailSwipeDecoded(
                        keyboard,
                        ip.xCoordinates,
                        ip.yCoordinates,
                        ip.times,
                        nPts,
                        topDecoded
                    )
                }
            }
            val out = ArrayList<SuggestedWordInfo>(words.size)
            for (i in words.indices) {
                val w = words[i]
                if (w.isEmpty()) continue
                val score = maxOf(50_000, 1_400_000 - i * 135_000)
                val flags = SuggestedWordInfo.KIND_CORRECTION or SuggestedWordInfo.KIND_FLAG_APPROPRIATE_FOR_AUTO_CORRECTION
                out.add(
                    SuggestedWordInfo(
                        w,
                        ctxText,
                        score,
                        flags,
                        dictForWord(w, locale),
                        SuggestedWordInfo.NOT_AN_INDEX,
                        SuggestedWordInfo.NOT_A_CONFIDENCE
                    )
                )
            }
            return out
        }

        // Non-batch typing or next-word prediction: NEVER trust stale ip.pointerSize > typedCodePoints!
        val typedStr = composedData.mTypedWord
        val typedCpCount = typedStr.codePointCount(0, typedStr.length)
        var validTapCoords = typedCpCount in 1..24 && nPts >= typedCpCount
        if (validTapCoords) {
            val xs = ip.xCoordinates
            val ys = ip.yCoordinates
            for (i in 0 until typedCpCount) {
                if (xs[i] <= 4 || ys[i] <= 4) {
                    validTapCoords = false
                    break
                }
            }
        }
        if (validTapCoords) {
            lastTapXs = ip.xCoordinates.copyOf(typedCpCount)
            lastTapYs = ip.yCoordinates.copyOf(typedCpCount)
            lastTapTs = if (ip.times.size >= typedCpCount) ip.times.copyOf(typedCpCount) else null
            lastTapCount = typedCpCount
            runCatching {
                TouchDatasetCollector.onTapCandidatesEvaluated(
                    keyboard,
                    typedStr,
                    lastTapXs,
                    lastTapYs,
                    lastTapTs,
                    typedCpCount
                )
            }
        } else {
            lastTapTs = null
            lastTapCount = 0
        }

        val raw = backend().decodeTaps(
            if (validTapCoords) lastTapXs else null,
            if (validTapCoords) lastTapYs else null,
            if (validTapCoords) lastTapTs else null,
            if (validTapCoords) typedCpCount else 0,
            typedStr,
            ctxText
        )
        if (raw.size <= 1) return emptyList()

        val hdr = raw[0]
        val shouldAutoCorrect = hdr.startsWith("AC:1")
        val replacePrevWord = if (hdr.contains("|RP:")) hdr.substringAfter("|RP:") else ""
        val isPrediction = composedData.mTypedWord.isEmpty() && nPts == 0
        val out = ArrayList<SuggestedWordInfo>(raw.size - 1)
        for (i in 1 until raw.size) {
            val w = raw[i]
            if (w.isEmpty()) continue
            val rankIdx = i - 1
            val kindFlags = when {
                isPrediction -> SuggestedWordInfo.KIND_PREDICTION
                rankIdx == 0 && shouldAutoCorrect ->
                    SuggestedWordInfo.KIND_WHITELIST or SuggestedWordInfo.KIND_FLAG_APPROPRIATE_FOR_AUTO_CORRECTION
                else -> SuggestedWordInfo.KIND_CORRECTION
            }
            val score = if (rankIdx == 0 && shouldAutoCorrect) {
                SuggestedWordInfo.MAX_SCORE - 500
            } else {
                200_000 - rankIdx * 5000
            }
            val info = SuggestedWordInfo(
                w,
                ctxText,
                score,
                kindFlags,
                dictForWord(w, locale),
                SuggestedWordInfo.NOT_AN_INDEX,
                SuggestedWordInfo.NOT_A_CONFIDENCE
            )
            if (rankIdx == 0 && replacePrevWord.isNotEmpty() && typedStr.isNotEmpty()) {
                info.wordToReplace = "$replacePrevWord $typedStr"
            }
            out.add(info)
        }
        return out
    }

    @JvmStatic
    fun onWordCommitted(word: String, ngramContext: NgramContext) {
        val incog = learningFrozenByPrivacy || (runCatching { Settings.getValues()?.mIncognitoModeEnabled }.getOrNull() == true)
        if (incog) {
            clearTapHistoryBuffer()
            return
        }
        if (!isReady() || word.isBlank()) return
        val cleanWord = word.trim()
        val ctxText = cleanContextString(ngramContext)
        if (!cleanWord.contains(' ')) {
            runCatching { TouchDatasetCollector.onWordCommitted(cleanWord) }
        }
        if (cleanWord.contains(' ')) {
            clearTapHistoryBuffer()
            val parts = cleanWord.split(Regex("\\s+")).filter { it.length >= 2 }
            if (parts.isEmpty()) return
            val work = {
                runCatching {
                    var runningCtx = ctxText
                    for (part in parts) {
                        backend().onWordCommitted(part, runningCtx, null, null, 0)
                        runningCtx = if (runningCtx.isEmpty()) part else "$runningCtx $part"
                    }
                }
            }
            if (runCommitsInlineForTests) work() else CoroutineScope(Dispatchers.Default).launch { work() }
            return
        }
        val nTaps = lastTapCount
        val xs = if (nTaps > 0) lastTapXs else null
        val ys = if (nTaps > 0) lastTapYs else null
        clearTapHistoryBuffer()
        val work = {
            runCatching {
                backend().onWordCommitted(cleanWord, ctxText, xs, ys, nTaps)
            }
        }
        if (runCommitsInlineForTests) work() else CoroutineScope(Dispatchers.Default).launch { work() }
    }

    @JvmStatic
    fun onBackspaceUnlearn(word: String) {
        clearTapHistoryBuffer()
        runCatching { TouchDatasetCollector.onBackspaceUnlearn(word) }
        if (!isReady() || word.isBlank()) return
        val clean = word.trim()
        val work = {
            runCatching {
                backend().onBackspaceUnlearn(clean)
            }
        }
        if (runCommitsInlineForTests) work() else CoroutineScope(Dispatchers.Default).launch { work() }
    }
}
