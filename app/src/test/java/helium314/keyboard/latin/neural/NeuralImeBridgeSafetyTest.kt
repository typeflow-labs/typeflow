// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.neural

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.android.inputmethod.keyboard.ProximityInfo
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.TouchPositionCorrection
import helium314.keyboard.keyboard.internal.UniqueKeysCache
import helium314.keyboard.latin.App
import helium314.keyboard.latin.InputAttributes
import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.NgramContext
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.common.ComposedData
import helium314.keyboard.latin.common.InputPointers
import helium314.keyboard.latin.common.LocaleUtils.constructLocale
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.SubtypeUtilsAdditional
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Locale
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
    NeuralTestShadowProximityInfo::class,
])
class NeuralImeBridgeSafetyTest {

    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val appContext: Context get() = ApplicationProvider.getApplicationContext<App>()
    private lateinit var tempDir: File
    private lateinit var fakeBackend: RecordingNativeBackend

    private class RecordingNativeBackend : NeuralImeBridge.NativeBackend {
        var ready: Boolean = true
        var lastIncognito: Boolean = false
        var lastAppPackage: String = ""
        var nextLearningEvent: String = ""
        var decodeTapsResult: Array<String> = arrayOf("AC:0", "привет", "прив")
        var decodeSwipeResult: Array<String> = arrayOf("привет", "прикол")
        val committedWords = mutableListOf<CommittedCall>()
        val unlearnedWords = mutableListOf<String>()
        val revertedPairs = mutableListOf<Pair<String, String>>()
        val layoutUpdates = mutableListOf<NeuralImeBridge.PackedLiveLayout>()
        val importedCapsules = mutableListOf<Pair<String, Boolean>>()
        var exportMagicToWrite: String = "NUP6"
        var exportPayloadBytes: Int = 32

        data class CommittedCall(
            val word: String,
            val contextText: String,
            val numTaps: Int
        )

        override fun isAvailableAndReady(): Boolean = ready

        override fun setPolicyFlags(
            preferEOverYo: Boolean,
            abstentionGate: Boolean,
            tttEnabled: Boolean,
            dualLayout: Boolean
        ) = Unit

        override fun setAutocorrectMode(mode: Int) = Unit

        override fun setIncognitoMode(incognito: Boolean) {
            lastIncognito = incognito
        }

        override fun setAppPackage(packageName: String) {
            lastAppPackage = packageName
        }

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
        ) {
            layoutUpdates.add(
                NeuralImeBridge.PackedLiveLayout(
                    lang = lang,
                    kbWidth = kbWidth,
                    kbHeight = kbHeight,
                    codes = codes.copyOf(),
                    cx = cx.copyOf(),
                    cy = cy.copyOf(),
                    rx = rx.copyOf(),
                    ry = ry.copyOf(),
                    numKeys = numKeys
                )
            )
        }

        override fun decodeSwipe(xs: IntArray, ys: IntArray, ts: IntArray, numPoints: Int, contextText: String): Array<String> =
            decodeSwipeResult

        override fun decodeTaps(
            xs: IntArray?,
            ys: IntArray?,
            ts: IntArray?,
            numTaps: Int,
            typedWord: String,
            contextText: String
        ): Array<String> = decodeTapsResult

        override fun onWordCommitted(word: String, contextText: String, tapXs: IntArray?, tapYs: IntArray?, numTaps: Int) {
            committedWords.add(CommittedCall(word, contextText, numTaps))
        }

        override fun onBackspaceUnlearn(cancelledWord: String) {
            unlearnedWords.add(cancelledWord)
        }

        override fun revertAutocorrectAndShield(origWord: String, correctedWord: String) {
            revertedPairs.add(origWord to correctedWord)
        }

        override fun consumeLearningEvent(): String = nextLearningEvent
        override fun addUserWord(word: String, addShield: Boolean): Boolean = true
        override fun removeUserWord(word: String): Boolean = true
        override fun getLearnedWordsJson(maxItems: Int): String = """{"shielded":[],"learned":[]}"""

        override fun exportMemoryCapsule(dstPath: String): Boolean {
            val out = File(dstPath)
            val buf = ByteArray(maxOf(4, exportPayloadBytes))
            val magicBytes = exportMagicToWrite.toByteArray(Charsets.US_ASCII)
            System.arraycopy(magicBytes, 0, buf, 0, minOf(4, magicBytes.size))
            out.writeBytes(buf)
            return true
        }

        override fun importMemoryCapsule(srcPath: String, merge: Boolean): Boolean {
            importedCapsules.add(srcPath to merge)
            return true
        }
    }

    @BeforeTest
    fun setUp() {
        tempDir = Files.createTempDirectory("typeflow_safety_test_").toFile()
        fakeBackend = RecordingNativeBackend()
        NeuralImeBridge.backendOverride = fakeBackend
        NeuralImeBridge.runCommitsInlineForTests = true
        NeuralImeBridge.resetSyncedLayoutCache()
        NeuralImeBridge.clearTapHistoryBuffer()
        NeuralImeBridge.syncIncognitoMode(false)
        appContext.prefs().edit {
            putBoolean(NeuralImeBridge.PREF_NEURAL_ENABLED, true)
            putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false)
        }
        NeuralImeBridge.applyPrefsToNative(appContext)
        TouchDatasetCollector.clearAll(appContext)
        TouchDatasetCollector.setOptInEnabled(appContext, true)
    }

    @AfterTest
    fun tearDown() {
        TouchDatasetCollector.setOptInEnabled(appContext, false)
        TouchDatasetCollector.clearAll(appContext)
        NeuralImeBridge.syncIncognitoMode(false)
        NeuralImeBridge.runCommitsInlineForTests = false
        NeuralImeBridge.backendOverride = null
        NeuralImeBridge.resetSyncedLayoutCache()
        tempDir.deleteRecursively()
    }

    @Test
    fun sensitiveAndIncognitoEditorInfosStrictlyFreezeTttLearningAndHistoryCapture() {
        val sensitiveEditors = listOf(
            "textPassword" to EditorInfo().apply {
                packageName = "com.bank.client"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            },
            "webPassword" to EditorInfo().apply {
                packageName = "org.browser.login"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            },
            "visiblePassword" to EditorInfo().apply {
                packageName = "com.bank.client"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            },
            "numberPasswordPin" to EditorInfo().apply {
                packageName = "com.bank.pin"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            },
            "numericPinOrOtp" to EditorInfo().apply {
                packageName = "com.auth.otp"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_NORMAL
            },
            "incognitoTextFlag" to EditorInfo().apply {
                packageName = "org.mozilla.firefox"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            },
            "incognitoNumericFlag" to EditorInfo().apply {
                packageName = "org.telegram.secret"
                inputType = InputType.TYPE_CLASS_NUMBER
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            }
        )

        val ruKb = buildKeyboard(Locale("ru"), "ru", numberRowEnabled = false)

        for ((label, editorInfo) in sensitiveEditors) {
            val attrs = InputAttributes(editorInfo, false, appContext.packageName)
            val sv = SettingsValues(appContext, appContext.prefs(), appContext.resources, attrs)

            // Verify password & NO_PERSONALIZED_LEARNING fields activate SettingsValues incognito or bridge freeze
            if (label.contains("Password", ignoreCase = true) || label.contains("incognito", ignoreCase = true)) {
                assertTrue(sv.mIncognitoModeEnabled, "Expected SettingsValues.mIncognitoModeEnabled=true for $label")
            }
            assertTrue(
                NeuralImeBridge.shouldFreezeLearningForEditor(editorInfo, sv.mIncognitoModeEnabled),
                "Expected shouldFreezeLearningForEditor=true for $label"
            )

            NeuralImeBridge.onEditorFocused(editorInfo, sv.mIncognitoModeEnabled)
            TouchDatasetCollector.onInputFieldChanged(appContext, editorInfo, sv.mIncognitoModeEnabled)

            assertTrue(NeuralImeBridge.isLearningFrozen(), "Expected bridge learning frozen for $label")
            assertTrue(fakeBackend.lastIncognito, "Expected native backend incognito=true for $label")

            // Simulate tap evaluations + word commit while inside the sensitive/incognito field
            val pointers = InputPointers(4).apply {
                addPointer(120, 140, 0, 0)
                addPointer(220, 150, 0, 35)
                addPointer(320, 145, 0, 70)
                addPointer(410, 155, 0, 105)
            }
            NeuralImeBridge.getSuggestions(
                ComposedData(pointers, false, "паро"),
                NgramContext.EMPTY_PREV_WORDS_INFO,
                ruKb,
                InputStyle.TYPING
            )
            NeuralImeBridge.onWordCommitted("пароль", NgramContext.EMPTY_PREV_WORDS_INFO)

            assertEquals(0, fakeBackend.committedWords.size, "TTT online learning must be 0 for $label")
            assertEquals(0, NeuralImeBridge.pendingTapBufferCount(), "Pending tap coordinates must be wiped for $label")
            assertEquals(0, TouchDatasetCollector.statsFlow.value.totalCount, "Dataset history capture must be 0 for $label")
        }

        // Returning to a regular chat text field must cleanly unfreeze online learning
        val normalChatEditor = EditorInfo().apply {
            packageName = "org.telegram.messenger"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        val normalAttrs = InputAttributes(normalChatEditor, false, appContext.packageName)
        val normalSv = SettingsValues(appContext, appContext.prefs(), appContext.resources, normalAttrs)
        assertFalse(normalSv.mIncognitoModeEnabled)
        assertFalse(NeuralImeBridge.shouldFreezeLearningForEditor(normalChatEditor, normalSv.mIncognitoModeEnabled))

        NeuralImeBridge.onEditorFocused(normalChatEditor, normalSv.mIncognitoModeEnabled)
        TouchDatasetCollector.onInputFieldChanged(appContext, normalChatEditor, normalSv.mIncognitoModeEnabled)

        assertFalse(NeuralImeBridge.isLearningFrozen())
        assertFalse(fakeBackend.lastIncognito)
        assertEquals("org.telegram.messenger", fakeBackend.lastAppPackage)

        val safePointers = InputPointers(6).apply {
            for (i in 0 until 6) addPointer(100 + i * 55, 160, 0, i * 28)
        }
        NeuralImeBridge.getSuggestions(
            ComposedData(safePointers, false, "привет"),
            NgramContext.EMPTY_PREV_WORDS_INFO,
            ruKb,
            InputStyle.TYPING
        )
        assertEquals(6, NeuralImeBridge.pendingTapBufferCount())
        NeuralImeBridge.onWordCommitted("привет", NgramContext.EMPTY_PREV_WORDS_INFO)

        assertEquals(1, fakeBackend.committedWords.size)
        assertEquals("привет", fakeBackend.committedWords.single().word)
        assertEquals(6, fakeBackend.committedWords.single().numTaps)
        assertEquals(1, TouchDatasetCollector.statsFlow.value.tapCount)
    }

    @Test
    fun backspaceUnlearnAndAutocorrectRevertTransitionCleanly() {
        val normalEditor = EditorInfo().apply {
            packageName = "com.chat.app"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
        }
        NeuralImeBridge.onEditorFocused(normalEditor, incognitoFromSettings = false)
        TouchDatasetCollector.onInputFieldChanged(appContext, normalEditor, incognito = false)
        val ruKb = buildKeyboard(Locale("ru"), "ru", numberRowEnabled = false)

        // 1. Tap commit -> Backspace unlearn rolls back both native TTT and touch history
        val tapPts = InputPointers(4).apply {
            for (i in 0 until 4) addPointer(90 + i * 60, 180, 0, i * 30)
        }
        NeuralImeBridge.getSuggestions(
            ComposedData(tapPts, false, "тест"),
            NgramContext.EMPTY_PREV_WORDS_INFO,
            ruKb,
            InputStyle.TYPING
        )
        NeuralImeBridge.onWordCommitted("тест", NgramContext.EMPTY_PREV_WORDS_INFO)
        assertEquals(1, fakeBackend.committedWords.size)
        assertEquals(1, TouchDatasetCollector.statsFlow.value.tapCount)

        NeuralImeBridge.onBackspaceUnlearn("тест")
        assertEquals(listOf("тест"), fakeBackend.unlearnedWords)
        assertEquals(0, NeuralImeBridge.pendingTapBufferCount())
        assertEquals(0, TouchDatasetCollector.statsFlow.value.tapCount)

        // 2. Autocorrect commit ("край") -> 1-tap revert & shield ("краш") updates target and shields original
        val acPts = InputPointers(4).apply {
            for (i in 0 until 4) addPointer(140 + i * 50, 210, 0, i * 25)
        }
        NeuralImeBridge.getSuggestions(
            ComposedData(acPts, false, "краш"),
            NgramContext.EMPTY_PREV_WORDS_INFO,
            ruKb,
            InputStyle.TYPING
        )
        NeuralImeBridge.onWordCommitted("край", NgramContext.EMPTY_PREV_WORDS_INFO)
        assertEquals(1, TouchDatasetCollector.statsFlow.value.tapCount)

        NeuralImeBridge.revertAutocorrectAndShield(origWord = "краш", correctedWord = "край")
        assertEquals(listOf("краш" to "край"), fakeBackend.revertedPairs)
        assertEquals(1, TouchDatasetCollector.statsFlow.value.tapCount)

        // 3. Swipe commit -> Backspace unlearn -> alternate suggestion chip recovery
        val swipePts = InputPointers(8).apply {
            for (i in 0 until 8) addPointer(80 + i * 45, 130 + (i % 3) * 35, 0, i * 18)
        }
        NeuralImeBridge.getSuggestions(
            ComposedData(swipePts, true, ""),
            NgramContext.EMPTY_PREV_WORDS_INFO,
            ruKb,
            InputStyle.TAIL_BATCH
        )
        NeuralImeBridge.onWordCommitted("привет", NgramContext.EMPTY_PREV_WORDS_INFO)
        assertEquals(1, TouchDatasetCollector.statsFlow.value.swipeCount)

        NeuralImeBridge.onBackspaceUnlearn("привет")
        assertEquals(0, TouchDatasetCollector.statsFlow.value.swipeCount)

        // User immediately picks alternate suggestion chip "прикол"
        NeuralImeBridge.onWordCommitted("прикол", NgramContext.EMPTY_PREV_WORDS_INFO)
        assertEquals(1, TouchDatasetCollector.statsFlow.value.swipeCount)

        // 4. Learning event banner strips decorative symbols & internal jargon (One UI 9 0% AI-Slop invariant)
        fakeBackend.nextLearningEvent = "✦ Иммунитет: «краш» ✨🛡"
        assertEquals("Без автозамены: «краш»", NeuralImeBridge.consumeLearningEvent())
    }

    @Test
    fun nupMemoryCapsuleFilenameAndBinaryMagicValidationRejectsInvalidInputs() {
        // Filename hygiene & path-traversal rejection
        assertTrue(NeuralImeBridge.isValidMemoryCapsuleFilename("typeflow_dictionary_backup.nup"))
        assertTrue(NeuralImeBridge.isValidMemoryCapsuleFilename("neural_user_profile_live.NUP"))
        assertFalse(NeuralImeBridge.isValidMemoryCapsuleFilename(null))
        assertFalse(NeuralImeBridge.isValidMemoryCapsuleFilename(""))
        assertFalse(NeuralImeBridge.isValidMemoryCapsuleFilename(".nup"))
        assertFalse(NeuralImeBridge.isValidMemoryCapsuleFilename(".hidden_profile.nup"))
        assertFalse(NeuralImeBridge.isValidMemoryCapsuleFilename("../escape.nup"))
        assertFalse(NeuralImeBridge.isValidMemoryCapsuleFilename("nested/dir.nup"))
        assertFalse(NeuralImeBridge.isValidMemoryCapsuleFilename("nested\\dir.nup"))
        assertFalse(NeuralImeBridge.isValidMemoryCapsuleFilename("keystore.properties"))
        assertFalse(NeuralImeBridge.isValidMemoryCapsuleFilename("swipe_encoder.onnx"))
        assertFalse(NeuralImeBridge.isValidMemoryCapsuleFilename("neural_user_profile_v5.bin", allowLegacyBin = false))
        assertTrue(NeuralImeBridge.isValidMemoryCapsuleFilename("neural_user_profile_v5.bin", allowLegacyBin = true))

        // Valid NUP4, NUP5, NUP6 headers (>= 17 bytes)
        for (magic in listOf("NUP4", "NUP5", "NUP6")) {
            val validFile = File(tempDir, "capsule_${magic.lowercase(Locale.ROOT)}.nup")
            val buf = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            buf.put(magic.toByteArray(Charsets.US_ASCII))
            buf.put(0x1D.toByte()) // policy flags
            buf.putLong(42L)       // bootstrapped_messages
            buf.putInt(0)          // n_user_words
            buf.putInt(0)          // n_shield
            validFile.writeBytes(buf.array())

            assertEquals(magic, NeuralImeBridge.readMemoryCapsuleMagic(validFile))
            assertTrue(NeuralImeBridge.hasValidMemoryCapsuleMagic(validFile))
            assertTrue(NeuralImeBridge.importMemoryCapsule(validFile, merge = true))
        }
        assertEquals(3, fakeBackend.importedCapsules.size)

        // Truncated NUP6 header (< 17 bytes) must be rejected before touching JNI
        val truncated = File(tempDir, "truncated.nup").apply {
            writeBytes("NUP6short".toByteArray(Charsets.US_ASCII))
        }
        assertFalse(NeuralImeBridge.hasValidMemoryCapsuleMagic(truncated))
        assertFalse(NeuralImeBridge.importMemoryCapsule(truncated, merge = true))
        assertEquals(3, fakeBackend.importedCapsules.size)

        // Corrupted / non-capsule files (ZIP, SQLite, unknown version NUP3) must be rejected
        for ((idx, badHeader) in listOf("PK\u0003\u0004", "SQLi", "NUP3", "ONNX").withIndex()) {
            val badFile = File(tempDir, "corrupt_$idx.nup")
            val payload = ByteArray(32)
            val hdrBytes = badHeader.toByteArray(Charsets.US_ASCII)
            System.arraycopy(hdrBytes, 0, payload, 0, 4)
            badFile.writeBytes(payload)

            assertFalse(NeuralImeBridge.hasValidMemoryCapsuleMagic(badFile))
            assertFalse(NeuralImeBridge.importMemoryCapsule(badFile, merge = true))
        }
        assertEquals(3, fakeBackend.importedCapsules.size)

        // Export validates filename & post-write magic
        val badExportTarget = File(tempDir, "wrong_ext.bin")
        assertFalse(NeuralImeBridge.exportMemoryCapsule(badExportTarget))

        val goodExportTarget = File(tempDir, "exported_backup.nup")
        fakeBackend.exportMagicToWrite = "NUP6"
        fakeBackend.exportPayloadBytes = 32
        assertTrue(NeuralImeBridge.exportMemoryCapsule(goodExportTarget))
        assertTrue(NeuralImeBridge.hasValidMemoryCapsuleMagic(goodExportTarget))
    }

    @Test
    fun setLiveLayoutPacksHitboxesAccuratelyAcrossNumberRowToggleGeometries() {
        for ((locale, layoutName, topLetterChar) in listOf(
            Triple(Locale.ENGLISH, "qwerty", 'q'),
            Triple(Locale("ru"), "ru", 'й')
        )) {
            NeuralImeBridge.resetSyncedLayoutCache()
            fakeBackend.layoutUpdates.clear()

            val kb4Row = buildKeyboard(locale, layoutName, numberRowEnabled = false)
            val kb5Row = buildKeyboard(locale, layoutName, numberRowEnabled = true)

            val packed4 = NeuralImeBridge.setLiveLayout(kb4Row)
            assertNotNull(packed4)
            assertEquals(locale.language, packed4.lang)
            assertEquals(kb4Row.sortedKeys.size, packed4.numKeys)
            assertEquals(packed4.numKeys, packed4.codes.size)
            assertEquals(packed4.numKeys, packed4.cx.size)
            assertEquals(packed4.numKeys, packed4.cy.size)
            assertEquals(packed4.numKeys, packed4.rx.size)
            assertEquals(packed4.numKeys, packed4.ry.size)
            assertEquals(1, fakeBackend.layoutUpdates.size)

            // Same Keyboard instance must be deduplicated without redundant JNI layout sync
            assertNull(NeuralImeBridge.setLiveLayout(kb4Row, force = false))
            assertEquals(1, fakeBackend.layoutUpdates.size)

            // Toggling number row ON builds a new 5-row Keyboard and immediately syncs new hitboxes
            val packed5 = NeuralImeBridge.setLiveLayout(kb5Row)
            assertNotNull(packed5)
            assertEquals(2, fakeBackend.layoutUpdates.size)
            assertEquals(packed4.numKeys + 10, packed5.numKeys, "Number row toggle must add 10 digit keys for $layoutName")

            for (digit in '0'..'9') {
                assertFalse(digit.code in packed4.codes, "4-row $layoutName should not contain separate '$digit' key")
                assertTrue(digit.code in packed5.codes, "5-row $layoutName must contain '$digit' key")
            }

            // Every hitbox center and half-axis must lie strictly within occupied keyboard bounds
            for (packed in listOf(packed4, packed5)) {
                assertTrue(packed.kbWidth > 0f && packed.kbHeight > 0f)
                for (i in 0 until packed.numKeys) {
                    assertTrue(packed.rx[i] > 0f && packed.ry[i] > 0f, "Non-positive key radius at index $i")
                    assertTrue(packed.cx[i] in 0f..packed.kbWidth, "cx[${packed.cx[i]}] out of [0, ${packed.kbWidth}]")
                    assertTrue(packed.cy[i] in 0f..packed.kbHeight, "cy[${packed.cy[i]}] out of [0, ${packed.kbHeight}]")
                }
            }

            // Top letter row shifts downward (cy_5row > cy_4row) and compresses vertically (ry_5row < ry_4row)
            val idx4 = packed4.codes.indexOf(topLetterChar.code)
            val idx5 = packed5.codes.indexOf(topLetterChar.code)
            assertTrue(idx4 >= 0 && idx5 >= 0, "Missing top letter '$topLetterChar' in $layoutName")
            assertTrue(
                packed5.cy[idx5] > packed4.cy[idx4],
                "Expected '$topLetterChar' cy to shift down when number row enabled (${packed4.cy[idx4]} -> ${packed5.cy[idx5]})"
            )
            assertTrue(
                packed5.ry[idx5] < packed4.ry[idx4],
                "Expected '$topLetterChar' ry to shrink in 5-row geometry (${packed4.ry[idx4]} -> ${packed5.ry[idx5]})"
            )
        }
    }

    @Test
    fun incognitoActivatedBeforeNativeReadyIsPreservedAndSyncedOnBackendReady() {
        fakeBackend.ready = false
        fakeBackend.lastIncognito = false

        val passwordEditor = EditorInfo().apply {
            packageName = "com.vault.app"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        NeuralImeBridge.onEditorFocused(passwordEditor, incognitoFromSettings = false)
        assertTrue(NeuralImeBridge.isLearningFrozen(), "Kotlin privacy shield must engage even before JNI finishes loading")

        // Once native backend becomes ready and applyPrefsToNative runs, incognito state must propagate immediately
        fakeBackend.ready = true
        NeuralImeBridge.applyPrefsToNative(appContext)
        assertTrue(fakeBackend.lastIncognito, "Delayed native initialization must inherit active incognito shield")
    }

    @Test
    fun multiWordCommitChainsRunningContextAndSkipsSingleLetterFragments() {
        val chatEditor = EditorInfo().apply {
            packageName = "com.chat.app"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        NeuralImeBridge.onEditorFocused(chatEditor, incognitoFromSettings = false)

        NeuralImeBridge.onWordCommitted("привет я уже дома", NgramContext.EMPTY_PREV_WORDS_INFO)
        // Single-char fragment "я" (< 2 chars) is skipped for multi-word paste learning; remaining 3 words chain context
        assertEquals(3, fakeBackend.committedWords.size)
        assertEquals("привет", fakeBackend.committedWords[0].word)
        assertEquals("", fakeBackend.committedWords[0].contextText)
        assertEquals("уже", fakeBackend.committedWords[1].word)
        assertEquals("привет", fakeBackend.committedWords[1].contextText)
        assertEquals("дома", fakeBackend.committedWords[2].word)
        assertEquals("привет уже", fakeBackend.committedWords[2].contextText)
    }

    @Test
    fun invalidOrDegenerateTapPointersAreStrippedBeforeTapDecoding() {
        val ruKb = buildKeyboard(Locale("ru"), "ru", numberRowEnabled = false)
        // Pointer at x=0, y=0 (synthetic non-touch codepoint input) must not be cached as valid tap geometry
        val degeneratePts = InputPointers(4).apply {
            addPointer(0, 0, 0, 0)
            addPointer(140, 150, 0, 20)
            addPointer(210, 155, 0, 40)
            addPointer(280, 150, 0, 60)
        }
        NeuralImeBridge.getSuggestions(
            ComposedData(degeneratePts, false, "тест"),
            NgramContext.EMPTY_PREV_WORDS_INFO,
            ruKb,
            InputStyle.TYPING
        )
        assertEquals(0, NeuralImeBridge.pendingTapBufferCount(), "Degenerate (0,0) coordinates must be rejected")
    }

    @Test
    fun supportsLocaleAcceptsStrictlyRussianAndEnglish() {
        assertTrue(NeuralImeBridge.supportsLocale(Locale("ru")))
        assertTrue(NeuralImeBridge.supportsLocale(Locale("ru", "RU")))
        assertTrue(NeuralImeBridge.supportsLocale(Locale.ENGLISH))
        assertTrue(NeuralImeBridge.supportsLocale(Locale.US))
        assertFalse(NeuralImeBridge.supportsLocale(Locale.GERMAN))
        assertFalse(NeuralImeBridge.supportsLocale(Locale.KOREAN))
        assertFalse(NeuralImeBridge.supportsLocale(null))
    }

    private fun buildKeyboard(locale: Locale, mainLayoutName: String, numberRowEnabled: Boolean): Keyboard {
        val subtype: InputMethodSubtype = if (locale.language == "ru") {
            SubtypeSettings.getResourceSubtypesForLocale("ru".constructLocale()).firstOrNull()
                ?: SubtypeUtilsAdditional.createEmojiCapableAdditionalSubtype(locale, mainLayoutName, false)
        } else {
            SubtypeUtilsAdditional.createEmojiCapableAdditionalSubtype(locale, mainLayoutName, true)
        }
        val editorInfo = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, numberRowEnabled)
        }
        val sv = SettingsValues(
            latinIME,
            latinIME.prefs(),
            latinIME.resources,
            InputAttributes(editorInfo, false, latinIME.packageName)
        )
        return KeyboardLayoutSet.Builder(latinIME, editorInfo, sv)
            .setKeyboardGeometry(1080, 660)
            .setSubtype(RichInputMethodSubtype.get(subtype))
            .disableTouchPositionCorrectionData()
            .build()
            .getKeyboard(KeyboardElement.ALPHABET)
    }
}

@Implements(ProximityInfo::class)
class NeuralTestShadowProximityInfo {
    @Implementation
    fun createNativeProximityInfo(tpc: TouchPositionCorrection): Long = 0L
}
