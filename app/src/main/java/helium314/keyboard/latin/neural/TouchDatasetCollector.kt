// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.neural

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.FileProvider
import androidx.core.content.edit
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.InputAttributes
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.utils.prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Privacy-first local opt-in touch trajectory collector (`(x, y, t) -> isolated_word`)
 * for crowdsourcing first-party CC0/commercial swipe & motor-tap datasets directly on device.
 *
 * Security & privacy invariants:
 * 1. Strictly opt-in (`PREF_OPT_IN`, default `false`) for background typing; Sprint mode only records inside the Sprint card.
 * 2. Never records in Incognito mode, password/PIN/phone/URI/email fields, or strings with digits/symbols/URLs.
 * 3. Zero sentence context (`prevWords` is never stored), zero app package names, zero wall-clock timestamps (`t[0] == 0`),
 *    and exported `.jsonl` records are shuffled randomly so sentence word order cannot be reconstructed.
 * 4. Automatic rollback on `Backspace` / word unlearn and target update on 1-tap autocorrect revert or suggestion-chip correction.
 */
object TouchDatasetCollector {
    private const val TAG = "TouchDatasetCollector"
    const val PREF_OPT_IN = "typeflow_touch_dataset_opt_in"
    private const val MAX_STORED_RECORDS = 50_000

    enum class SprintCategory { SWIPE_RU, SLANG_RU, TAP_RU }

    data class DatasetStats(
        val swipeCount: Int = 0,
        val tapCount: Int = 0,
        val sprintCount: Int = 0,
        val layoutCount: Int = 0
    ) {
        val totalCount: Int get() = swipeCount + tapCount
    }

    data class SprintProgressEvent(
        val seq: Long = 0L,
        val recordedWord: String = "",
        val decodedWord: String = "",
        val pointsCount: Int = 0,
        val isSwipe: Boolean = true
    )

    private data class StoredRecord(
        val id: Long,
        val isSwipe: Boolean,
        val mode: String, // "bg" or "sprint"
        var word: String,
        val typed: String?,
        val lang: String,
        val layoutHash: String,
        var corrected: Boolean,
        val xs: IntArray,
        val ys: IntArray,
        val tsRel: IntArray
    ) {
        fun toExportJson(): JSONObject = JSONObject().apply {
            put("word", word)
            if (!isSwipe && !typed.isNullOrEmpty()) {
                put("typed", typed)
            }
            put("lang", lang)
            put("layout", layoutHash)
            put("mode", mode)
            if (corrected) put("corrected", true)
            put("n", xs.size)
            put("x", JSONArray(xs.toList()))
            put("y", JSONArray(ys.toList()))
            put("t", JSONArray(tsRel.toList()))
        }

        fun toDiskJson(): JSONObject = toExportJson().apply {
            put("id", id)
            put("kind", if (isSwipe) "swipe" else "tap")
        }
    }

    private data class PendingSwipe(
        val layoutHash: String,
        val lang: String,
        val xs: IntArray,
        val ys: IntArray,
        val tsRel: IntArray,
        val top1Decoded: String,
        val capturedElapsedMs: Long
    )

    private data class PendingTap(
        val layoutHash: String,
        val lang: String,
        val typedStr: String,
        val xs: IntArray,
        val ys: IntArray,
        val tsRel: IntArray,
        val capturedElapsedMs: Long
    )

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    @Volatile private var appCtx: Context? = null
    @Volatile private var initialized = false
    @Volatile private var optInBackground = false
    @Volatile private var safeFieldActive = true

    // Active Sprint state (non-null ONLY while user is actively inside the Sprint card)
    @Volatile private var sprintTargetWord: String? = null
    @Volatile private var sprintCategory: SprintCategory = SprintCategory.SWIPE_RU

    private var nextId = 1L
    private val records = ArrayList<StoredRecord>()
    private val layouts = LinkedHashMap<String, JSONObject>()
    private var lastSyncedKeyboardIdentity = 0
    private var currentLayoutHash = ""
    private var currentLayoutLang = "ru"

    private var pendingSwipe: PendingSwipe? = null
    private var recoverableSwipeAfterUnlearn: PendingSwipe? = null
    private var pendingTap: PendingTap? = null
    private var lastCommittedBgId: Long = -1L
    private var lastCommittedBgWord: String = ""
    private var lastSprintRecordId: Long = -1L

    private val _statsFlow = MutableStateFlow(DatasetStats())
    val statsFlow: StateFlow<DatasetStats> = _statsFlow.asStateFlow()

    private val _sprintEventFlow = MutableStateFlow(SprintProgressEvent())
    val sprintEventFlow: StateFlow<SprintProgressEvent> = _sprintEventFlow.asStateFlow()

    fun ensureInitialized(context: Context) {
        val ctx = context.applicationContext
        appCtx = ctx
        optInBackground = ctx.prefs().getBoolean(PREF_OPT_IN, false)
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            initialized = true
            ioScope.launch {
                loadFromDisk(ctx)
            }
        }
    }

    fun isOptInEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return optInBackground
    }

    fun setOptInEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        optInBackground = enabled
        context.prefs().edit { putBoolean(PREF_OPT_IN, enabled) }
        if (!enabled) {
            synchronized(lock) {
                pendingSwipe = null
                recoverableSwipeAfterUnlearn = null
                pendingTap = null
            }
        }
    }

    fun startSprintPrompt(word: String?, category: SprintCategory) {
        synchronized(lock) {
            sprintTargetWord = word?.trim()?.takeIf { it.isNotEmpty() }
            sprintCategory = category
            pendingSwipe = null
            pendingTap = null
        }
    }

    fun stopSprint() {
        synchronized(lock) {
            sprintTargetWord = null
        }
    }

    fun undoLastSprintRecord(): Boolean {
        val ctx = appCtx ?: return false
        var removed = false
        synchronized(lock) {
            if (lastSprintRecordId > 0L) {
                val idx = records.indexOfLast { it.id == lastSprintRecordId && it.mode == "sprint" }
                if (idx >= 0) {
                    val recId = records[idx].id
                    records.removeAt(idx)
                    lastSprintRecordId = records.lastOrNull { it.mode == "sprint" }?.id ?: -1L
                    removed = true
                    publishStatsLocked()
                    appendTombstoneAsync(ctx, recId)
                }
            }
        }
        return removed
    }

    @JvmStatic
    fun onInputFieldChanged(context: Context, editorInfo: EditorInfo?, incognito: Boolean) {
        ensureInitialized(context)
        // Before switching field state, flush any uncancelled swipe >= 300ms old (e.g. user swiped 1 word and tapped Send)
        synchronized(lock) {
            val ps = pendingSwipe
            val now = android.os.SystemClock.elapsedRealtime()
            if (ps != null && sprintTargetWord == null && optInBackground && safeFieldActive && !incognito) {
                if (now - ps.capturedElapsedMs in 280L..25_000L && isCleanVocabularyWord(ps.top1Decoded)) {
                    recordSwipeLocked(
                        ctx = context.applicationContext,
                        word = ps.top1Decoded.lowercase(Locale.ROOT),
                        lang = ps.lang,
                        layoutHash = ps.layoutHash,
                        mode = "bg",
                        corrected = false,
                        xs = ps.xs,
                        ys = ps.ys,
                        tsRel = ps.tsRel
                    )
                }
            }
            pendingSwipe = null
            recoverableSwipeAfterUnlearn = null
            pendingTap = null
        }

        if (editorInfo == null || incognito) {
            safeFieldActive = false
            return
        }
        val attrs = InputAttributes(editorInfo, false, "")
        val isText = (attrs.mInputType and InputType.TYPE_CLASS_TEXT) != 0
        val variation = attrs.mInputType and InputType.TYPE_MASK_VARIATION
        val isEmailOrUri = InputTypeUtils.isEmailVariation(variation) || InputTypeUtils.isUriOrEmailType(attrs.mInputType)
        safeFieldActive = isText && !attrs.mIsPasswordField && !attrs.mNoLearning && !isEmailOrUri
    }

    @JvmStatic
    fun onRawDeletePressed() {
        synchronized(lock) {
            // User pressed Backspace before pending swipe/tap was committed: discard uncommitted buffer immediately
            pendingSwipe = null
            pendingTap = null
        }
    }

    fun onKeyboardSynced(keyboard: Keyboard) {
        val ctx = appCtx ?: return
        if (!optInBackground && sprintTargetWord == null) return
        val kh = System.identityHashCode(keyboard)
        if (kh == lastSyncedKeyboardIdentity && currentLayoutHash.isNotEmpty()) return

        val lang = keyboard.mId.locale.language.lowercase(Locale.ROOT)
        val w = keyboard.mOccupiedWidth
        val h = keyboard.mOccupiedHeight
        val keysArr = JSONArray()
        var hashAcc = (w * 31 + h) * 31 + lang.hashCode()
        for (k in keyboard.sortedKeys) {
            if (k.code <= 32) continue
            val label = k.outputText ?: StringUtils.newSingleCodePointString(k.code)
            val cx = ((k.x + 0.5f * k.width) * 10f).roundToInt() / 10f
            val cy = ((k.y + 0.5f * k.height) * 10f).roundToInt() / 10f
            val rx = ((0.5f * k.width) * 10f).roundToInt() / 10f
            val ry = ((0.5f * k.height) * 10f).roundToInt() / 10f
            hashAcc = ((hashAcc * 31 + k.code) * 31 + cx.toInt()) * 31 + cy.toInt()
            keysArr.put(
                JSONObject().apply {
                    put("c", label)
                    put("code", k.code)
                    put("cx", cx.toDouble())
                    put("cy", cy.toDouble())
                    put("rx", rx.toDouble())
                    put("ry", ry.toDouble())
                }
            )
        }
        val hexHash = Integer.toUnsignedString(hashAcc, 16)
        synchronized(lock) {
            lastSyncedKeyboardIdentity = kh
            currentLayoutHash = hexHash
            currentLayoutLang = lang
            if (!layouts.containsKey(hexHash)) {
                val layoutObj = JSONObject().apply {
                    put("lang", lang)
                    put("width", w)
                    put("height", h)
                    put("keys", keysArr)
                }
                layouts[hexHash] = layoutObj
                publishStatsLocked()
                saveLayoutsAsync(ctx, HashMap(layouts))
            }
        }
    }

    fun onTailSwipeDecoded(
        keyboard: Keyboard,
        xCoords: IntArray,
        yCoords: IntArray,
        times: IntArray,
        nPts: Int,
        top1Decoded: String
    ) {
        val ctx = appCtx ?: return
        if (nPts < 4) return
        val sprintPrompt = sprintTargetWord
        val incognito = runCatching { Settings.getValues()?.mIncognitoModeEnabled == true }.getOrDefault(false)
        if (incognito) return
        if (sprintPrompt == null && (!optInBackground || !safeFieldActive)) return

        onKeyboardSynced(keyboard)
        val count = minOf(nPts, xCoords.size, yCoords.size)
        if (count < 4) return
        val xs = xCoords.copyOf(count)
        val ys = yCoords.copyOf(count)
        val tsRel = normalizeTimestamps(times, count)

        synchronized(lock) {
            val lHash = currentLayoutHash.ifEmpty { "default_${currentLayoutLang}" }
            val lang = currentLayoutLang
            recoverableSwipeAfterUnlearn = null

            if (sprintPrompt != null && sprintCategory != SprintCategory.TAP_RU) {
                val rec = recordSwipeLocked(
                    ctx = ctx,
                    word = sprintPrompt.lowercase(Locale.ROOT),
                    lang = lang,
                    layoutHash = lHash,
                    mode = "sprint",
                    corrected = !sprintPrompt.equals(top1Decoded, ignoreCase = true),
                    xs = xs,
                    ys = ys,
                    tsRel = tsRel
                )
                lastSprintRecordId = rec.id
                pendingSwipe = null
                val nextSeq = _sprintEventFlow.value.seq + 1L
                _sprintEventFlow.value = SprintProgressEvent(
                    seq = nextSeq,
                    recordedWord = sprintPrompt,
                    decodedWord = top1Decoded,
                    pointsCount = count,
                    isSwipe = true
                )
                return
            }

            if (optInBackground && safeFieldActive && sprintPrompt == null) {
                pendingSwipe = PendingSwipe(
                    layoutHash = lHash,
                    lang = lang,
                    xs = xs,
                    ys = ys,
                    tsRel = tsRel,
                    top1Decoded = top1Decoded,
                    capturedElapsedMs = android.os.SystemClock.elapsedRealtime()
                )
            }
        }
    }

    fun onTapCandidatesEvaluated(
        keyboard: Keyboard,
        typedStr: String,
        xs: IntArray?,
        ys: IntArray?,
        ts: IntArray?,
        nTaps: Int
    ) {
        if (nTaps < 2 || xs == null || ys == null) return
        val sprintPrompt = sprintTargetWord
        val incognito = runCatching { Settings.getValues()?.mIncognitoModeEnabled == true }.getOrDefault(false)
        if (incognito) return
        if (sprintPrompt == null && (!optInBackground || !safeFieldActive)) return

        onKeyboardSynced(keyboard)
        val count = minOf(nTaps, xs.size, ys.size)
        if (count < 2) return
        val cXs = xs.copyOf(count)
        val cYs = ys.copyOf(count)
        val cTs = normalizeTimestamps(ts, count)

        synchronized(lock) {
            recoverableSwipeAfterUnlearn = null
            pendingTap = PendingTap(
                layoutHash = currentLayoutHash.ifEmpty { "default_${currentLayoutLang}" },
                lang = currentLayoutLang,
                typedStr = typedStr,
                xs = cXs,
                ys = cYs,
                tsRel = cTs,
                capturedElapsedMs = android.os.SystemClock.elapsedRealtime()
            )
        }
    }

    fun onWordCommitted(committedWord: String) {
        val ctx = appCtx ?: return
        val clean = committedWord.trim()
        if (clean.isEmpty()) return
        val incognito = runCatching { Settings.getValues()?.mIncognitoModeEnabled == true }.getOrDefault(false)
        if (incognito) return

        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(lock) {
            val sprintPrompt = sprintTargetWord
            // 1. Active Tap Sprint commit
            if (sprintPrompt != null && sprintCategory == SprintCategory.TAP_RU) {
                val pt = pendingTap
                pendingTap = null
                if (pt != null && now - pt.capturedElapsedMs <= 15_000L && pt.xs.size >= 2) {
                    val rec = recordTapLocked(
                        ctx = ctx,
                        word = sprintPrompt.lowercase(Locale.ROOT),
                        typed = pt.typedStr.lowercase(Locale.ROOT),
                        lang = pt.lang,
                        layoutHash = pt.layoutHash,
                        mode = "sprint",
                        corrected = !sprintPrompt.equals(pt.typedStr, ignoreCase = true),
                        xs = pt.xs,
                        ys = pt.ys,
                        tsRel = pt.tsRel
                    )
                    lastSprintRecordId = rec.id
                    val nextSeq = _sprintEventFlow.value.seq + 1L
                    _sprintEventFlow.value = SprintProgressEvent(
                        seq = nextSeq,
                        recordedWord = sprintPrompt,
                        decodedWord = clean,
                        pointsCount = pt.xs.size,
                        isSwipe = false
                    )
                }
                return
            }

            if (!optInBackground || !safeFieldActive || sprintPrompt != null) {
                pendingSwipe = null
                recoverableSwipeAfterUnlearn = null
                pendingTap = null
                return
            }

            if (!isCleanVocabularyWord(clean)) {
                pendingSwipe = null
                recoverableSwipeAfterUnlearn = null
                pendingTap = null
                return
            }
            val normWord = clean.lowercase(Locale.ROOT)

            // 2. Did user pick an alternative suggestion chip right after a swipe unlearn?
            val recov = recoverableSwipeAfterUnlearn
            recoverableSwipeAfterUnlearn = null
            if (recov != null && now - recov.capturedElapsedMs <= 12_000L) {
                val rec = recordSwipeLocked(
                    ctx = ctx,
                    word = normWord,
                    lang = recov.lang,
                    layoutHash = recov.layoutHash,
                    mode = "bg",
                    corrected = true,
                    xs = recov.xs,
                    ys = recov.ys,
                    tsRel = recov.tsRel
                )
                lastCommittedBgId = rec.id
                lastCommittedBgWord = normWord
                return
            }

            // 3. Normal pending swipe commit
            val ps = pendingSwipe
            pendingSwipe = null
            if (ps != null && now - ps.capturedElapsedMs <= 20_000L) {
                val rec = recordSwipeLocked(
                    ctx = ctx,
                    word = normWord,
                    lang = ps.lang,
                    layoutHash = ps.layoutHash,
                    mode = "bg",
                    corrected = !clean.equals(ps.top1Decoded, ignoreCase = true),
                    xs = ps.xs,
                    ys = ps.ys,
                    tsRel = ps.tsRel
                )
                lastCommittedBgId = rec.id
                lastCommittedBgWord = normWord
                pendingTap = null
                return
            }

            // 4. Normal pending tap commit
            val pt = pendingTap
            pendingTap = null
            if (pt != null && now - pt.capturedElapsedMs <= 15_000L && isCleanVocabularyWord(pt.typedStr)) {
                val rec = recordTapLocked(
                    ctx = ctx,
                    word = normWord,
                    typed = pt.typedStr.lowercase(Locale.ROOT),
                    lang = pt.lang,
                    layoutHash = pt.layoutHash,
                    mode = "bg",
                    corrected = !normWord.equals(pt.typedStr, ignoreCase = true),
                    xs = pt.xs,
                    ys = pt.ys,
                    tsRel = pt.tsRel
                )
                lastCommittedBgId = rec.id
                lastCommittedBgWord = normWord
            }
        }
    }

    fun onBackspaceUnlearn(word: String) {
        val ctx = appCtx ?: return
        val clean = word.trim().lowercase(Locale.ROOT)
        synchronized(lock) {
            pendingSwipe = null
            pendingTap = null
            if (records.isEmpty()) return
            val idx = if (lastCommittedBgId > 0L) {
                records.indexOfLast { it.id == lastCommittedBgId }
            } else {
                records.indexOfLast { it.mode == "bg" && it.word == clean }
            }
            if (idx >= 0) {
                val removed = records.removeAt(idx)
                lastCommittedBgId = -1L
                lastCommittedBgWord = ""
                if (removed.isSwipe) {
                    recoverableSwipeAfterUnlearn = PendingSwipe(
                        layoutHash = removed.layoutHash,
                        lang = removed.lang,
                        xs = removed.xs,
                        ys = removed.ys,
                        tsRel = removed.tsRel,
                        top1Decoded = removed.word,
                        capturedElapsedMs = android.os.SystemClock.elapsedRealtime()
                    )
                }
                publishStatsLocked()
                appendTombstoneAsync(ctx, removed.id)
            }
        }
    }

    fun onRevertAutocorrect(origWord: String, correctedWord: String) {
        val ctx = appCtx ?: return
        val origClean = origWord.trim().lowercase(Locale.ROOT)
        val corrClean = correctedWord.trim().lowercase(Locale.ROOT)
        if (!isCleanVocabularyWord(origClean)) {
            onBackspaceUnlearn(corrClean)
            return
        }
        synchronized(lock) {
            val idx = records.indexOfLast { it.mode == "bg" && it.word == corrClean }
            if (idx >= 0) {
                val rec = records[idx]
                rec.word = origClean
                rec.corrected = true
                appendRecordAsync(ctx, rec.toDiskJson())
            }
        }
    }

    fun clearAll(context: Context) {
        ensureInitialized(context)
        synchronized(lock) {
            records.clear()
            pendingSwipe = null
            recoverableSwipeAfterUnlearn = null
            pendingTap = null
            lastCommittedBgId = -1L
            lastSprintRecordId = -1L
            publishStatsLocked()
        }
        ioScope.launch {
            runCatching {
                val dir = datasetDir(context.applicationContext)
                File(dir, "records.jsonl").delete()
            }
        }
    }

    fun writeExportZipToStream(context: Context, out: OutputStream): DatasetStats {
        ensureInitialized(context)
        val snapshotRecords: List<StoredRecord>
        val snapshotLayouts: Map<String, JSONObject>
        val stats: DatasetStats
        synchronized(lock) {
            snapshotRecords = records.map { it.copy() }
            snapshotLayouts = HashMap(layouts)
            stats = computeStatsLocked()
        }

        val swipes = snapshotRecords.filter { it.isSwipe }.shuffled(Random(System.nanoTime()))
        val taps = snapshotRecords.filter { !it.isSwipe }.shuffled(Random(System.nanoTime() xor 0x5A5AL))

        ZipOutputStream(out).use { zos ->
            zos.setLevel(6)

            // 1. manifest.json
            val manifest = JSONObject().apply {
                put("schema", "typeflow_touch_dataset_v1")
                put("app_version", BuildConfig.VERSION_NAME)
                put("export_date", SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()))
                put("license", "CC0-1.0")
                put("privacy_mode", "isolated_words_shuffled_zero_context_relative_time")
                put("swipe_count", swipes.size)
                put("tap_count", taps.size)
                put("sprint_count", snapshotRecords.count { it.mode == "sprint" })
                put("layout_count", snapshotLayouts.size)
            }
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 2. layouts.json
            val layoutsObj = JSONObject()
            for ((k, v) in snapshotLayouts) {
                layoutsObj.put(k, v)
            }
            zos.putNextEntry(ZipEntry("layouts.json"))
            zos.write(layoutsObj.toString(2).toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 3. swipes.jsonl (shuffled)
            zos.putNextEntry(ZipEntry("swipes.jsonl"))
            val swipeWriter = zos.bufferedWriter(Charsets.UTF_8)
            for (rec in swipes) {
                swipeWriter.write(rec.toExportJson().toString())
                swipeWriter.write("\n")
            }
            swipeWriter.flush()
            zos.closeEntry()

            // 4. taps.jsonl (shuffled)
            zos.putNextEntry(ZipEntry("taps.jsonl"))
            val tapWriter = zos.bufferedWriter(Charsets.UTF_8)
            for (rec in taps) {
                tapWriter.write(rec.toExportJson().toString())
                tapWriter.write("\n")
            }
            tapWriter.flush()
            zos.closeEntry()
        }
        return stats
    }

    /**
     * Writes a shareable `.zip` into `filesDir/gesture_data/` and returns its `FileProvider` URI
     * so the user can send it directly to Telegram ("Избранное"), LocalSend, Drive, or any app in 1 tap.
     */
    fun buildShareableZipUri(context: Context): android.net.Uri? {
        return runCatching {
            val shareDir = File(context.filesDir, context.getString(R.string.gesture_data_directory))
            if (!shareDir.exists()) shareDir.mkdirs()
            // Clean up older temporary zip files
            shareDir.listFiles()?.forEach { f ->
                if (f.name.startsWith("typeflow_touch_dataset_") && f.name.endsWith(".zip")) {
                    f.delete()
                }
            }
            val stamp = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())
            val zipFile = File(shareDir, "typeflow_touch_dataset_$stamp.zip")
            zipFile.outputStream().use { os ->
                writeExportZipToStream(context, os)
            }
            FileProvider.getUriForFile(
                context,
                context.getString(R.string.gesture_data_provider_authority),
                zipFile
            )
        }.onFailure { e ->
            Log.e(TAG, "Failed to build shareable dataset zip", e)
        }.getOrNull()
    }

    private fun recordSwipeLocked(
        ctx: Context,
        word: String,
        lang: String,
        layoutHash: String,
        mode: String,
        corrected: Boolean,
        xs: IntArray,
        ys: IntArray,
        tsRel: IntArray
    ): StoredRecord {
        if (records.size >= MAX_STORED_RECORDS) {
            records.removeAt(0)
        }
        val rec = StoredRecord(
            id = nextId++,
            isSwipe = true,
            mode = mode,
            word = word,
            typed = null,
            lang = lang,
            layoutHash = layoutHash,
            corrected = corrected,
            xs = xs,
            ys = ys,
            tsRel = tsRel
        )
        records.add(rec)
        publishStatsLocked()
        appendRecordAsync(ctx, rec.toDiskJson())
        return rec
    }

    private fun recordTapLocked(
        ctx: Context,
        word: String,
        typed: String,
        lang: String,
        layoutHash: String,
        mode: String,
        corrected: Boolean,
        xs: IntArray,
        ys: IntArray,
        tsRel: IntArray
    ): StoredRecord {
        if (records.size >= MAX_STORED_RECORDS) {
            records.removeAt(0)
        }
        val rec = StoredRecord(
            id = nextId++,
            isSwipe = false,
            mode = mode,
            word = word,
            typed = typed,
            lang = lang,
            layoutHash = layoutHash,
            corrected = corrected,
            xs = xs,
            ys = ys,
            tsRel = tsRel
        )
        records.add(rec)
        publishStatsLocked()
        appendRecordAsync(ctx, rec.toDiskJson())
        return rec
    }

    private fun normalizeTimestamps(times: IntArray?, count: Int): IntArray {
        val out = IntArray(count)
        if (times == null || times.size < count || count == 0) {
            for (i in 0 until count) out[i] = i * 16
            return out
        }
        val t0 = times[0]
        var prev = 0
        for (i in 0 until count) {
            val dt = (times[i] - t0).coerceAtLeast(prev)
            out[i] = dt
            prev = dt
        }
        return out
    }

    /**
     * Strict word hygiene filter for background mode:
     * - length 2..28 characters
     * - strictly pure Cyrillic (`а-яё`) or pure Latin (`a-z`), optionally single internal hyphen
     * - rejects digits, mixed scripts, ALL-CAPS acronyms (>=3 uppercase chars), URLs, emails, handles.
     */
    private fun isCleanVocabularyWord(raw: String): Boolean {
        val w = raw.trim()
        if (w.length !in 2..28) return false
        var upperCount = 0
        var hasCyr = false
        var hasLat = false
        for (i in w.indices) {
            val ch = w[i]
            if (ch.isUpperCase()) upperCount++
            when {
                ch in 'а'..'я' || ch in 'А'..'Я' || ch == 'ё' || ch == 'Ё' -> hasCyr = true
                ch in 'a'..'z' || ch in 'A'..'Z' -> hasLat = true
                ch == '-' && i > 0 && i < w.lastIndex -> {}
                else -> return false
            }
        }
        if (hasCyr && hasLat) return false
        if (upperCount >= 2) return false // Skip abbreviations, acronyms, CamelCase secrets
        return hasCyr || hasLat
    }

    private fun computeStatsLocked(): DatasetStats {
        var sw = 0
        var tp = 0
        var sp = 0
        for (r in records) {
            if (r.isSwipe) sw++ else tp++
            if (r.mode == "sprint") sp++
        }
        return DatasetStats(
            swipeCount = sw,
            tapCount = tp,
            sprintCount = sp,
            layoutCount = layouts.size
        )
    }

    private fun publishStatsLocked() {
        _statsFlow.value = computeStatsLocked()
    }

    private fun datasetDir(ctx: Context): File {
        val d = File(ctx.filesDir, "touch_dataset")
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun saveLayoutsAsync(ctx: Context, copy: Map<String, JSONObject>) {
        ioScope.launch {
            runCatching {
                val root = JSONObject()
                for ((k, v) in copy) root.put(k, v)
                val tmp = File(datasetDir(ctx), "layouts.json.tmp")
                val dst = File(datasetDir(ctx), "layouts.json")
                tmp.writeText(root.toString(), Charsets.UTF_8)
                if (!tmp.renameTo(dst)) {
                    tmp.copyTo(dst, overwrite = true)
                    tmp.delete()
                }
            }
        }
    }

    private fun appendRecordAsync(ctx: Context, obj: JSONObject) {
        val line = obj.toString() + "\n"
        ioScope.launch {
            runCatching {
                File(datasetDir(ctx), "records.jsonl").appendText(line, Charsets.UTF_8)
            }
        }
    }

    private fun appendTombstoneAsync(ctx: Context, deletedId: Long) {
        val line = """{"del":$deletedId}""" + "\n"
        ioScope.launch {
            runCatching {
                File(datasetDir(ctx), "records.jsonl").appendText(line, Charsets.UTF_8)
            }
        }
    }

    private fun loadFromDisk(ctx: Context) {
        runCatching {
            val dir = datasetDir(ctx)
            val layoutsFile = File(dir, "layouts.json")
            val loadedLayouts = LinkedHashMap<String, JSONObject>()
            if (layoutsFile.isFile) {
                val root = JSONObject(layoutsFile.readText(Charsets.UTF_8))
                val keys = root.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    root.optJSONObject(k)?.let { loadedLayouts[k] = it }
                }
            }

            val recFile = File(dir, "records.jsonl")
            val byId = LinkedHashMap<Long, StoredRecord>()
            var maxId = 0L
            if (recFile.isFile) {
                recFile.useLines(Charsets.UTF_8) { lines ->
                    for (line in lines) {
                        val s = line.trim()
                        if (s.isEmpty()) continue
                        val obj = runCatching { JSONObject(s) }.getOrNull() ?: continue
                        if (obj.has("del")) {
                            byId.remove(obj.optLong("del", -1L))
                            continue
                        }
                        val id = obj.optLong("id", 0L)
                        if (id <= 0L) continue
                        if (id > maxId) maxId = id
                        val xArr = obj.optJSONArray("x") ?: continue
                        val yArr = obj.optJSONArray("y") ?: continue
                        val tArr = obj.optJSONArray("t") ?: continue
                        val n = minOf(xArr.length(), yArr.length(), tArr.length())
                        if (n < 2) continue
                        val xs = IntArray(n) { xArr.optInt(it) }
                        val ys = IntArray(n) { yArr.optInt(it) }
                        val ts = IntArray(n) { tArr.optInt(it) }
                        byId[id] = StoredRecord(
                            id = id,
                            isSwipe = obj.optString("kind", "swipe") == "swipe",
                            mode = obj.optString("mode", "bg"),
                            word = obj.optString("word", ""),
                            typed = obj.optString("typed", "").takeIf { it.isNotEmpty() },
                            lang = obj.optString("lang", "ru"),
                            layoutHash = obj.optString("layout", ""),
                            corrected = obj.optBoolean("corrected", false),
                            xs = xs,
                            ys = ys,
                            tsRel = ts
                        )
                    }
                }
            }

            synchronized(lock) {
                for ((k, v) in loadedLayouts) {
                    if (!layouts.containsKey(k)) layouts[k] = v
                }
                val merged = ArrayList<StoredRecord>(byId.values)
                if (records.isNotEmpty()) {
                    val shift = maxId
                    for (r in records) {
                        merged.add(r.copy(id = r.id + shift))
                    }
                }
                records.clear()
                records.addAll(merged.takeLast(MAX_STORED_RECORDS))
                nextId = (records.maxOfOrNull { it.id } ?: maxId) + 1L
                publishStatsLocked()
            }
        }.onFailure { e ->
            Log.w(TAG, "Could not load touch dataset cache", e)
        }
    }

    val SPRINT_WORDS_SWIPE_RU = listOf(
        "архитектура", "клавиатура", "траектория", "вероятность", "алгоритм",
        "нейросеть", "словарь", "контекст", "автозамена", "настройка",
        "сообщение", "телефон", "программа", "разработка", "интерфейс",
        "скорость", "точность", "движение", "память", "проверка",
        "сегодня", "завтра", "почему", "конечно", "вообще",
        "кстати", "наверное", "пожалуйста", "спасибо", "хорошо",
        "отлично", "понятно", "сделать", "работать", "посмотреть",
        "проблема", "решение", "качество", "система", "структура",
        "расстояние", "производная", "уравнение", "функция", "матрица",
        "градиент", "обучение", "адаптация", "калибровка", "статистика",
        "безопасность", "приватность", "история", "картинка", "документ",
        "обновление", "версия", "приложение", "устройство", "платформа",
        "инструмент", "результат", "сравнение", "таблица", "график",
        "где", "что", "уже", "еще", "или", "как", "тут", "там"
    )

    val SPRINT_WORDS_SLANG_RU = listOf(
        "краудсорсинг", "нейронка", "деплой", "свайп", "промпт",
        "бэкенд", "фронтенд", "чекпоинт", "инференс", "квантизация",
        "хотфикс", "багфикс", "роллбэк", "дедлайн", "созвон",
        "ревью", "апрув", "реджект", "фича", "таргет",
        "пайплайн", "тензор", "токен", "адаптер", "лора",
        "коммит", "ребейз", "мержить", "пушить", "ветка",
        "контейнер", "кластер", "воркер", "шедулер", "парсер",
        "телеметрия", "бейзлайн", "абляция", "оверфит", "метрика",
        "буфер", "скрины", "капсула", "войс", "кружок",
        "чекнуть", "скинуть", "залить", "пофиксить", "потестить",
        "откатить", "докрутить", "поднять", "собрать", "выкатить",
        "щас", "норм", "кста", "имхо", "пруф", "треш", "кайф"
    )
}
