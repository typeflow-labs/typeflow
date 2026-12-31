// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.PersistableBundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.ClipboardHistoryManager
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
])
class ClipboardLifecycleAndWatcherTest {

    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val historyManager: ClipboardHistoryManager get() = latinIME.clipboardHistoryManager
    private val dao: ClipboardDao get() = ClipboardDao.getInstance(latinIME)!!
    private val systemClipboard: ClipboardManager
        get() = latinIME.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private lateinit var tempDir: File
    private var fakeNowMs: Long = 1_700_000_000_000L

    @BeforeTest
    fun setUp() {
        tempDir = Files.createTempDirectory("typeflow_clip_test_").toFile()
        fakeNowMs = 1_700_000_000_000L
        ClipboardHistoryManager.clockMillis = { fakeNowMs }
        ShadowInputMethodService.reset()

        latinIME.prefs().edit {
            putBoolean(Settings.PREF_ENABLE_CLIPBOARD_HISTORY, true)
            putBoolean(Settings.PREF_SUGGEST_CLIPBOARD_CONTENT, true)
            putBoolean(Settings.PREF_CLIPBOARD_USE_FILES, true)
            putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false)
            putInt(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME, 120)
            remove("typeflow_pinned_slash_triggers_v1")
        }
        Settings.getInstance().loadSettings(latinIME)
        dao.listener = null
        dao.clear()
        systemClipboard.setPrimaryClip(ClipData.newPlainText("", ""))
    }

    @AfterTest
    fun tearDown() {
        ClipboardHistoryManager.clockMillis = { System.currentTimeMillis() }
        dao.listener = null
        dao.clear()
        tempDir.deleteRecursively()
    }

    @Test
    fun focusSyncDoesNotBumpUnchangedPrimaryTextAboveNewerImageOrPinnedClips() {
        // 1. At t = 10_000, user copies a plain text clip into system primaryClip and focuses an input field.
        val tText = fakeNowMs + 10_000L
        fakeNowMs = tText
        systemClipboard.setPrimaryClip(ClipData.newPlainText("chat", "Старый скопированный текст"))
        historyManager.syncFromSystemClipboardOnFocus()

        val initialTextEntry = dao.getAll().firstOrNull { it.text == "Старый скопированный текст" }
        assertNotNull(initialTextEntry)
        val recordedInitialTs = initialTextEntry.timeStamp

        // 2. At t = 25_000, a newer screenshot image arrives in ClipboardDao AND a pinned snippet exists,
        // while system primaryClip still holds the unchanged "Старый скопированный текст".
        val tScreenshot = fakeNowMs + 15_000L
        fakeNowMs = tScreenshot
        val pngFile = createTinyPngFile("Screenshot_20261231_035500.png")
        val imageEntry = dao.addClipUri(
            tScreenshot,
            false,
            Uri.fromFile(pngFile),
            ClipDescription("Скриншот", arrayOf("image/png")),
            latinIME
        )
        assertNotNull(imageEntry, "Expected screenshot URI to be ingested into ClipboardDao")
        assertTrue(imageEntry.isImage)

        dao.addClip(tText - 5_000L, true, "Закреплённый шаблон")

        // 3. At t = 45_000 and t = 55_000, IME regains focus repeatedly without any new copy action.
        fakeNowMs = tScreenshot + 20_000L
        val discovered1 = historyManager.syncFromSystemClipboardOnFocus()
        fakeNowMs = tScreenshot + 30_000L
        val discovered2 = historyManager.syncFromSystemClipboardOnFocus()

        assertFalse(discovered1, "Re-observing unchanged primaryClip on focus must not report a new primary clip")
        assertFalse(discovered2, "Second focus sync on unchanged primaryClip must remain idempotent")

        val afterEntries = historyManager.getFilteredEntries(ClipboardHistoryManager.FILTER_ALL)
        assertEquals(3, afterEntries.size)

        // Ordering invariant: [0] Pinned clip, [1] Newer screenshot image (tScreenshot), [2] Old text (recordedInitialTs)
        assertTrue(afterEntries[0].isPinned, "Pinned clip must stay first")
        assertEquals(imageEntry.id, afterEntries[1].id, "Newer image clip must stay above unchanged old primaryClip text")
        assertEquals("Старый скопированный текст", afterEntries[2].text)
        assertEquals(
            recordedInitialTs,
            afterEntries[2].timeStamp,
            "Unchanged primaryClip text timestamp must NOT be bumped on focus"
        )
        assertTrue(afterEntries[1].timeStamp > afterEntries[2].timeStamp)

        // Inline suggestion bar must prefer the fresher screenshot chip ("Вставить") over the older stale text clip!
        val parent = FrameLayout(latinIME)
        val chipView = historyManager.getClipboardSuggestionView(
            EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT },
            parent
        )
        assertNotNull(chipView)
        val chipText = chipView.findViewById<TextView>(R.id.clipboard_suggestion_text)
        assertEquals("Вставить", chipText.text.toString())
    }

    @Test
    fun samsungSmartSelectAndScreenshotsPathsAreClassifiedAccurately() {
        // Positive Samsung One UI (SmartSelect, Smart_Select, AISelect, ScreenCapture) & AOSP Screenshots paths
        assertTrue(
            ClipboardHistoryManager.isScreenshotOrSmartSelectMedia(
                displayName = "Screenshot_20261231-035500_Telegram.jpg",
                relativePath = "DCIM/Screenshots/"
            )
        )
        assertTrue(
            ClipboardHistoryManager.isScreenshotOrSmartSelectMedia(
                displayName = "20261231_035512.png",
                relativePath = "Pictures/SmartSelect/"
            ),
            "Numeric filename inside Samsung Pictures/SmartSelect/ must be recognized"
        )
        assertTrue(
            ClipboardHistoryManager.isScreenshotOrSmartSelectMedia(
                displayName = "20261231_035600.png",
                relativePath = "Pictures/Smart_Select/"
            )
        )
        assertTrue(
            ClipboardHistoryManager.isScreenshotOrSmartSelectMedia(
                displayName = "SmartSelect_20261231_035512.gif",
                relativePath = "Pictures/"
            )
        )
        assertTrue(
            ClipboardHistoryManager.isScreenshotOrSmartSelectMedia(
                displayName = "20261231_035700.png",
                relativePath = "DCIM/AISelect/"
            )
        )
        assertTrue(
            ClipboardHistoryManager.isScreenshotOrSmartSelectMedia(
                displayName = "20261231_035800.png",
                relativePath = "DCIM/ScreenCapture/"
            )
        )
        assertTrue(
            ClipboardHistoryManager.isScreenshotOrSmartSelectMedia(
                displayName = "Скриншот_31-12-2026.png",
                relativePath = "Pictures/"
            )
        )

        // Negative cases: regular camera shots and messenger downloads must NOT be auto-ingested under full permission
        assertFalse(
            ClipboardHistoryManager.isScreenshotOrSmartSelectMedia(
                displayName = "20261231_142233.jpg",
                relativePath = "DCIM/Camera/",
                isPartialUserSelected = false
            )
        )
        assertFalse(
            ClipboardHistoryManager.isScreenshotOrSmartSelectMedia(
                displayName = "IMG_20261231_9999.jpg",
                relativePath = "Pictures/Telegram/",
                isPartialUserSelected = false
            )
        )

        // Android 14+ partial visual media access: user explicitly selected a specific photo for TypeFlow
        assertTrue(
            ClipboardHistoryManager.isScreenshotOrSmartSelectMedia(
                displayName = "20261231_142233.jpg",
                relativePath = "DCIM/Camera/",
                isPartialUserSelected = true
            )
        )
    }

    @Test
    fun sensitiveExtraClipStaysRamOnlyAndAutoExpiresAt60SecondsAlongWithOtpTtl() {
        // 1. Sensitive clip (ClipDescription.EXTRA_IS_SENSITIVE) from password manager: 0 SQLite writes + 60s RAM TTL
        val sensitiveDesc = ClipDescription("Vault Password", arrayOf("text/plain")).apply {
            extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        val sensitiveClip = ClipData(sensitiveDesc, ClipData.Item("CorrectHorseBatteryStaple!42"))
        systemClipboard.setPrimaryClip(sensitiveClip)
        historyManager.onPrimaryClipChanged()

        assertTrue(
            dao.getAll().none { it.text?.contains("CorrectHorse") == true },
            "EXTRA_IS_SENSITIVE clip must NEVER be persisted to SQLite ClipboardDao"
        )
        assertTrue(historyManager.hasActiveEphemeralSensitiveClip())

        // Even if system clipboard is cleared by the password manager, RAM secret survives up to 59.999s masked
        systemClipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        fakeNowMs += 59_999L
        assertTrue(historyManager.hasActiveEphemeralSensitiveClip())

        val parent = FrameLayout(latinIME)
        val maskedChip = historyManager.getClipboardSuggestionView(
            EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD },
            parent
        )
        assertNotNull(maskedChip)
        val maskedText = maskedChip.findViewById<TextView>(R.id.clipboard_suggestion_text).text.toString()
        assertEquals("••••••••", maskedText, "Sensitive suggestion chip must be strictly masked")

        // At +60.000s (SENSITIVE_TTL_MILLIS), ephemeral secret strictly expires and disappears
        fakeNowMs += 2L
        assertFalse(historyManager.hasActiveEphemeralSensitiveClip())
        assertNull(
            historyManager.getClipboardSuggestionView(
                EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT },
                parent
            ),
            "Expired 60s sensitive clip must not produce a suggestion chip"
        )

        // 2. One-time SMS/OTP extraction & unpinned auto-expiry
        assertEquals("482915", ClipboardHistoryManager.extractOtpCode("Код подтверждения входа: 482915"))
        assertEquals("7391", ClipboardHistoryManager.extractOtpCode("Банк 2026: ваш одноразовый код 7391"))

        val oldOtpTs = System.currentTimeMillis() - 4 * 60 * 1000L // 4 minutes old (> 3-min OTP TTL, < 120-min general retention)
        dao.addClip(oldOtpTs, false, "Ваш код входа: 551902")
        dao.addClip(oldOtpTs, false, "Обычная текстовая заметка без одноразового пароля")
        dao.addClip(oldOtpTs, true, "Код домофона: 9988")
        assertEquals(3, dao.count())

        dao.clearOldClips(now = true)
        val remainingTexts = dao.getAll().mapNotNull { it.text }
        assertFalse(
            remainingTexts.contains("Ваш код входа: 551902"),
            "Unpinned OTP older than 3 minutes must be auto-purged while regular notes remain"
        )
        assertTrue(remainingTexts.contains("Обычная текстовая заметка без одноразового пароля"))
        assertTrue(remainingTexts.contains("Код домофона: 9988"), "Pinned code must never be auto-expired")
    }

    @Test
    fun multiPasteStackPreservesExact1To2To3SelectionOrderAndSkipsImages() {
        dao.addClip(1_000L, false, "Шаг А")
        dao.addClip(2_000L, false, "Шаг Б")
        dao.addClip(3_000L, false, "Шаг В")
        val png = createTinyPngFile("Screenshot_stack.png")
        val img = dao.addClipUri(
            4_000L,
            false,
            Uri.fromFile(png),
            ClipDescription("Image", arrayOf("image/png")),
            latinIME
        )
        assertNotNull(img)

        val idA = dao.getAll().first { it.text == "Шаг А" }.id
        val idB = dao.getAll().first { it.text == "Шаг Б" }.id
        val idC = dao.getAll().first { it.text == "Шаг В" }.id

        val noopKeyListener = object : OnKeyEventListener {
            override fun onKeyDown(clipId: Long) = Unit
            override fun onKeyUp(clipId: Long) = Unit
        }
        val stackCountsObserved = mutableListOf<Int>()
        val adapter = ClipboardAdapter(
            clipboardLayoutParams = ClipboardLayoutParams(latinIME),
            keyEventListener = noopKeyListener,
            onStackSelectionChanged = { cnt -> stackCountsObserved.add(cnt) }
        ).apply {
            clipboardHistoryManager = historyManager
        }

        adapter.setStackSelectionMode(true)
        assertTrue(adapter.stackSelectMode)
        assertEquals(0, adapter.selectedStackCount())

        // Image cards must be rejected from text multi-paste stack
        assertFalse(adapter.toggleStackSelection(img.id))
        assertEquals(0, adapter.selectedStackCount())

        // Select in explicit 1 -> 2 -> 3 user tap order: idB -> idA -> idC
        assertTrue(adapter.toggleStackSelection(idB))
        assertTrue(adapter.toggleStackSelection(idA))
        assertTrue(adapter.toggleStackSelection(idC))

        assertEquals(3, adapter.selectedStackCount())
        assertEquals(
            listOf("Шаг Б", "Шаг А", "Шаг В"),
            adapter.getSelectedStackEntries().map { it.text },
            "Multi-Paste Stack must preserve exact 1 -> 2 -> 3 selection order regardless of timestamp sort"
        )

        // Toggling off item #2 (idA) compacts stack to 1 -> 2 ("Шаг Б", "Шаг В"); re-tapping appends at #3
        assertTrue(adapter.toggleStackSelection(idA))
        assertEquals(listOf("Шаг Б", "Шаг В"), adapter.getSelectedStackEntries().map { it.text })
        assertTrue(adapter.toggleStackSelection(idA))
        assertEquals(listOf("Шаг Б", "Шаг В", "Шаг А"), adapter.getSelectedStackEntries().map { it.text })

        // Exiting stack selection mode clears all selections cleanly
        adapter.setStackSelectionMode(false)
        assertFalse(adapter.stackSelectMode)
        assertEquals(0, adapter.selectedStackCount())
        assertTrue(adapter.getSelectedStackEntries().isEmpty())
    }

    @Test
    fun slashSnippetsResolveRequisitesInnCardAndPhoneAndCommitCleanly() {
        val requisitesText = "ООО Вектор, ИНН 7707083893, карта 4532 0151 1283 0366, тел. +7 (999) 123-45-67"
        val innText = "7707083893"
        val cardText = "4532 0151 1283 0366"
        val phoneText = "+7 (999) 123-45-67"

        assertEquals("реквизиты", ClipboardSlashSnippets.inferSmartDefaultTrigger(requisitesText))
        assertEquals("инн", ClipboardSlashSnippets.inferSmartDefaultTrigger(innText))
        assertEquals("карта", ClipboardSlashSnippets.inferSmartDefaultTrigger(cardText))
        assertEquals("тел", ClipboardSlashSnippets.inferSmartDefaultTrigger(phoneText))

        dao.addClip(1_000L, true, requisitesText)
        dao.addClip(2_000L, true, innText)
        dao.addClip(3_000L, true, cardText)
        dao.addClip(4_000L, true, phoneText)
        // Unpinned entry must never leak into /-snippet triggers
        dao.addClip(5_000L, false, "Незакреплённый текст")

        val allEntries = dao.getAll()

        val allSlash = ClipboardSlashSnippets.findMatchingSnippets(latinIME, allEntries, "")
        assertEquals(setOf("реквизиты", "инн", "карта", "тел"), allSlash.map { it.trigger }.toSet())

        val reqMatch = ClipboardSlashSnippets.findMatchingSnippets(latinIME, allEntries, "реквизиты").single()
        assertEquals("реквизиты", reqMatch.trigger)
        assertEquals(requisitesText, reqMatch.entry.text)

        val innMatch = ClipboardSlashSnippets.findMatchingSnippets(latinIME, allEntries, "инн").first { it.trigger == "инн" }
        assertEquals(innText, innMatch.entry.text)

        val cardMatches = ClipboardSlashSnippets.findMatchingSnippets(latinIME, allEntries, "карта")
        val cardMatch = cardMatches.first { it.trigger == "карта" }
        assertEquals("карта", cardMatch.trigger)
        assertEquals(cardText, cardMatch.entry.text)
        assertEquals("/карта · 4532 ••0366", cardMatch.chipPreview, "Bank card preview chip must mask middle PAN digits")

        val phoneMatch = ClipboardSlashSnippets.findMatchingSnippets(latinIME, allEntries, "тел").first { it.trigger == "тел" }
        assertEquals("тел", phoneMatch.trigger)
        assertEquals(phoneText, phoneMatch.entry.text)

        // End-to-end inline /-snippet suggestion bar + click expansion replaces "/инн" token before cursor
        ShadowInputMethodService.text = "Мой /инн"
        ShadowInputMethodService.selectionStart = ShadowInputMethodService.text.length
        ShadowInputMethodService.selectionEnd = ShadowInputMethodService.text.length
        val ei = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT
            initialSelStart = ShadowInputMethodService.selectionStart
            initialSelEnd = ShadowInputMethodService.selectionEnd
        }
        latinIME.mHandler.onStartInput(ei, false)
        latinIME.mHandler.onStartInputView(ei, false)

        val activeQuery = ClipboardSlashSnippets.extractActiveSlashQuery(ShadowInputMethodService.textBeforeCursor)
        assertEquals("инн", activeQuery)
        val slashScroll = historyManager.getSlashSnippetSuggestionView(
            ShadowInputMethodService.textBeforeCursor,
            FrameLayout(latinIME)
        ) as? HorizontalScrollView
        assertNotNull(slashScroll, "Expected non-null inline /-snippet suggestion bar for '/инн'")
        val pillRow = slashScroll.getChildAt(0) as LinearLayout
        val innPill = pillRow.getChildAt(0) as TextView
        assertTrue(innPill.text.toString().startsWith("/инн"))
        innPill.performClick()
        assertEquals("Мой 7707083893", ShadowInputMethodService.text)
    }

    @Test
    fun cleanTrackingUrlStripsUtmAndClickIdsWhilePreservingFunctionalParameters() {
        val dirty = "https://market.example.ru/item/42?id=42&utm_source=tg&utm_campaign=winter&yclid=12345&fbclid=abc&tab=specs"
        assertEquals(
            "https://market.example.ru/item/42?id=42&tab=specs",
            ClipboardHistoryManager.cleanTrackingUrl(dirty)
        )
        val allTracking = "https://blog.example.com/post?utm_medium=social&gclid=999&igshid=xyz"
        assertEquals(
            "https://blog.example.com/post",
            ClipboardHistoryManager.cleanTrackingUrl(allTracking)
        )
    }

    @Test
    fun slashSnippetTriggerCyclingDisableSentinelAndDuplicateSuffixesWorkCleanly() {
        dao.addClip(1_000L, true, "4532 0151 1283 0366")
        dao.addClip(2_000L, true, "4532 0151 1283 0366") // duplicate card text won't insert twice, use another valid Luhn card
        dao.addClip(2_500L, true, "4111 1111 1111 1111")
        val cards = dao.getAll().filter { it.isPinned }
        assertEquals(2, cards.size)

        // Two pinned cards auto-disambiguate triggers into "/карта" and "/карта2"
        val matches = ClipboardSlashSnippets.findMatchingSnippets(latinIME, dao.getAll(), "карта")
        assertEquals(listOf("карта", "карта2"), matches.map { it.trigger })

        // Cycle first entry through all preset triggers until disabled sentinel (null), then re-enable
        val target = cards.first()
        assertEquals("карта", ClipboardSlashSnippets.getTriggerForPinnedEntry(latinIME, target))
        var current: String? = "карта"
        var steps = 0
        while (current != null && steps < 15) {
            current = ClipboardSlashSnippets.cycleTriggerForPinnedEntry(latinIME, target)
            steps++
        }
        assertNull(current, "Cycling past last preset trigger must reach disabled sentinel (null)")
        assertNull(ClipboardSlashSnippets.getTriggerForPinnedEntry(latinIME, target))

        // Disabled entry is excluded from /-snippet suggestions; cycling once more restores smart default ("карта")
        assertEquals(1, ClipboardSlashSnippets.findMatchingSnippets(latinIME, dao.getAll(), "").size)
        assertEquals("карта", ClipboardSlashSnippets.cycleTriggerForPinnedEntry(latinIME, target))
    }

    @Test
    fun softClearAndUndoProtectPinnedEntriesAndRestoreUnpinnedEntries() {
        dao.addClip(1_000L, true, "Закреплённый ключ")
        dao.addClip(2_000L, false, "Временная заметка 1")
        dao.addClip(3_000L, false, "Временная заметка 2")

        val noopKeyListener = object : OnKeyEventListener {
            override fun onKeyDown(clipId: Long) = Unit
            override fun onKeyUp(clipId: Long) = Unit
        }
        val adapter = ClipboardAdapter(
            clipboardLayoutParams = ClipboardLayoutParams(latinIME),
            keyEventListener = noopKeyListener
        ).apply {
            clipboardHistoryManager = historyManager
        }
        assertEquals(3, adapter.visibleTotalCount())

        // Soft clear hides only the 2 non-pinned entries while keeping pinned visible
        assertEquals(2, adapter.stageSoftClearNonPinned())
        assertTrue(adapter.hasPendingSoftClear())
        assertEquals(1, adapter.visibleTotalCount())

        // Undo restores all 3 entries intact
        assertTrue(adapter.undoSoftClear())
        assertFalse(adapter.hasPendingSoftClear())
        assertEquals(3, adapter.visibleTotalCount())

        // Re-staging and committing permanently deletes only the 2 non-pinned entries
        assertEquals(2, adapter.stageSoftClearNonPinned())
        adapter.commitSoftClearIfAny()
        assertEquals(1, dao.count())
        assertEquals("Закреплённый ключ", dao.getAll().single().text)
    }

    private fun createTinyPngFile(name: String): File {
        val f = File(tempDir, name)
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(42, 44, 51))
        f.outputStream().use { os ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os)
        }
        return f
    }
}
