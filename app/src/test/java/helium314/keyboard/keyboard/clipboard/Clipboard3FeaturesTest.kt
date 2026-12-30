// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class Clipboard3FeaturesTest {

    @Test
    fun luhnAndRussianInnChecksumsAreExact() {
        // Valid Luhn test card (standard ISO/IEC 7812 test vector 4532 0151 1283 0366)
        assertTrue(ClipboardTextAtomizer.passesLuhn("4532015112830366"))
        assertFalse(ClipboardTextAtomizer.passesLuhn("4532015112830367"))
        assertFalse(ClipboardTextAtomizer.passesLuhn("0000000000000000"))

        // Official Sberbank PJSC 10-digit INN (7707083893)
        assertTrue(ClipboardTextAtomizer.passesRussianInnChecksum("7707083893"))
        assertFalse(ClipboardTextAtomizer.passesRussianInnChecksum("7707083894"))
    }

    @Test
    fun extractAtomsParsesRequisitesMessageCleanly() {
        val msg = """
            Перевод на карту 4532 0151 1283 0366 или СБП 8 (999) 123-45-67.
            ИНН 7707083893, код выдачи СДЭК 584920, сервер 192.168.1.42:8080,
            чек: https://shop.example.ru/order/77?utm_source=tg&yclid=999888&id=77
        """.trimIndent()

        val atoms = ClipboardTextAtomizer.extractAtoms(msg)
        val byKind = atoms.associateBy { it.kind }

        assertEquals("4532015112830366", byKind[ClipboardTextAtomizer.AtomKind.BANK_CARD]?.textToCommit)
        assertEquals("+79991234567", byKind[ClipboardTextAtomizer.AtomKind.PHONE]?.textToCommit)
        assertEquals("7707083893", byKind[ClipboardTextAtomizer.AtomKind.INN]?.textToCommit)
        assertEquals("584920", byKind[ClipboardTextAtomizer.AtomKind.OTP_CODE]?.textToCommit)
        assertEquals("192.168.1.42:8080", byKind[ClipboardTextAtomizer.AtomKind.IP_HOST]?.textToCommit)
        assertEquals("https://shop.example.ru/order/77?id=77", byKind[ClipboardTextAtomizer.AtomKind.CLEAN_URL]?.textToCommit)
    }

    @Test
    fun brokenPdfLineBreaksAreHealedPreservingParagraphsAndLists() {
        val pdfText = """
            Ориентированная алгеб-
            раическая топология кривой
            строго разделяет зеркальные свайпы.

            Основные инварианты:
            - Персистентность Морса
            - Площадь Леви
        """.trimIndent()

        assertTrue(ClipboardTextAtomizer.hasBrokenPdfLineBreaks(pdfText))
        val reflowed = ClipboardTextAtomizer.reflowBrokenPdfLines(pdfText)
        assertTrue(reflowed.contains("Ориентированная алгебраическая топология кривой строго разделяет зеркальные свайпы."))
        assertTrue(reflowed.contains("\n- Персистентность Морса\n- Площадь Леви"))
    }

    @Test
    fun slashQueryExtractorRejectsUrlsAndPaths() {
        assertEquals("", ClipboardSlashSnippets.extractActiveSlashQuery("/"))
        assertEquals("карта", ClipboardSlashSnippets.extractActiveSlashQuery("Привет /карта"))
        assertEquals("рек", ClipboardSlashSnippets.extractActiveSlashQuery("Скинь\n/рек"))

        assertNull(ClipboardSlashSnippets.extractActiveSlashQuery("https://google.com/search"))
        assertNull(ClipboardSlashSnippets.extractActiveSlashQuery("30/12/2026"))
        assertNull(ClipboardSlashSnippets.extractActiveSlashQuery("a/b"))
        assertNull(ClipboardSlashSnippets.extractActiveSlashQuery("/карта и текст"))

        assertEquals("карта", ClipboardSlashSnippets.inferSmartDefaultTrigger("4532 0151 1283 0366"))
        assertEquals("инн", ClipboardSlashSnippets.inferSmartDefaultTrigger("7707083893"))
        assertEquals("тел", ClipboardSlashSnippets.inferSmartDefaultTrigger("+7 (999) 123-45-67"))
        assertEquals("адрес", ClipboardSlashSnippets.inferSmartDefaultTrigger("г. Москва, ул. Вавилова, д. 19, кв. 45"))
    }

    @Test
    fun smartTrimAndPrivacyMosaicWorkOnScreenshotBitmap() {
        // Synthetic 540x1200 portrait screenshot: dark status bar (0..48), bright body (48..1136), dark nav bar (1136..1200)
        val bmp = Bitmap.createBitmap(540, 1200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint()
        paint.color = Color.rgb(18, 19, 24)
        canvas.drawRect(0f, 0f, 540f, 48f, paint)
        paint.color = Color.rgb(245, 246, 250)
        canvas.drawRect(0f, 48f, 540f, 1136f, paint)
        // Draw high-contrast black digits rectangle in center (x=200..320, y=500..540)
        paint.color = Color.rgb(10, 10, 10)
        canvas.drawRect(220f, 505f, 260f, 535f, paint)
        paint.color = Color.rgb(18, 19, 24)
        canvas.drawRect(0f, 1136f, 540f, 1200f, paint)

        val trimRect = ClipboardImageEditor.detectSmartTrimRect(bmp)
        assertNotNull(trimRect)
        assertTrue(trimRect.top in 36..68, "Expected top status bar cut around 48px, got ${trimRect.top}")
        assertTrue(trimRect.bottom in 1120..1175, "Expected bottom nav bar cut around 1136px, got ${trimRect.bottom}")

        val trimmed = ClipboardImageEditor.applySmartTrim(bmp)
        assertNotNull(trimmed)
        assertTrue(trimmed.height < bmp.height - 60)

        val beforePixel = bmp.getPixel(225, 520)
        val redacted = ClipboardImageEditor.applyPrivacyMosaicStroke(
            bmp,
            listOf(PointF(190f, 520f), PointF(310f, 520f)),
            brushRadiusPx = 28f
        )
        val afterPixel = redacted.getPixel(225, 520)
        assertNotEquals(beforePixel, afterPixel, "Mosaic redaction must alter high-contrast pixels along stroke")
    }
}
