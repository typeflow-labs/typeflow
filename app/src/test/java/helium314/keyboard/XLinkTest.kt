package helium314.keyboard

import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.App
import helium314.keyboard.latin.common.Links
import helium314.keyboard.latin.common.LocaleUtils.constructLocale
import helium314.keyboard.latin.dictionary.getKnownDictionariesForLocale
import helium314.keyboard.latin.settings.Defaults.default
import helium314.keyboard.latin.utils.LayoutType
import helium314.keyboard.latin.utils.LayoutType.Companion.folder
import helium314.keyboard.latin.utils.LayoutUtils
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.mainLayoutNameOrQwerty
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.URI
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class XLinkTest { // Keep X prefix so Robolectric sandbox ordering matches SubtypeTest expectations.
    @Test fun knownDictionaries() {
        val context = ApplicationProvider.getApplicationContext<App>()
        val lines = context.assets.open("dictionaries_in_dict_repo.txt").reader().readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        assertTrue(lines.size >= 50, "Expected populated dictionaries_in_dict_repo.txt, got ${lines.size} lines")

        val localesToVerify = linkedSetOf(Locale("ru"), Locale.ENGLISH, Locale.US)
        for (line in lines) {
            val localeStr = if (line.startsWith("cldr,")) {
                line.substringAfter("cldr,")
            } else {
                val parts = line.split("_", limit = 2)
                assertTrue(parts.size == 2, "Malformed dictionary registry entry: $line")
                parts[1].substringBefore("__")
            }
            assertTrue(localeStr.isNotBlank(), "Blank locale in dictionary registry entry: $line")
            localesToVerify.add(localeStr.constructLocale())
        }

        // Offline validation of dictionary descriptors & URL syntax (zero external HTTP requests).
        for (loc in listOf(Locale("ru"), Locale.US, "de".constructLocale(), "es".constructLocale())) {
            val dicts = getKnownDictionariesForLocale(loc, context)
            assertTrue(dicts.isNotEmpty(), "Expected known dictionaries for locale $loc")
            dicts.forEach { (label, url) ->
                assertTrue(label.isNotBlank(), "Blank dictionary label for $loc")
                assertValidHttpsUrlOffline(url)
                assertTrue(url.endsWith(".dict"), "Expected .dict URL, got $url")
            }
        }
    }

    @Test fun readmeLinks() {
        // Offline verification of TypeFlow's shipped core RU + EN fallback dictionaries in APK assets.
        val context = ApplicationProvider.getApplicationContext<App>()
        val shippedDicts = context.assets.list("dicts")?.toSet().orEmpty()
        assertTrue("main_ru.dict" in shippedDicts, "Expected main_ru.dict in assets/dicts, found $shippedDicts")
        assertTrue("main_en-US.dict" in shippedDicts, "Expected main_en-US.dict in assets/dicts, found $shippedDicts")
        for (dictName in listOf("main_ru.dict", "main_en-US.dict")) {
            val byteCount = context.assets.open("dicts/$dictName").use { it.readBytes().size }
            assertTrue(byteCount > 1024, "Expected non-trivial binary dictionary $dictName, got $byteCount bytes")
        }
    }

    @Test fun layoutsLinks() {
        // Offline verification that every declared resource subtype resolves a valid main layout asset.
        val context = ApplicationProvider.getApplicationContext<App>()
        val subtypes = SubtypeSettings.getAllAvailableSubtypes()
        assertTrue(subtypes.isNotEmpty(), "Expected non-empty resource subtypes")
        for (subtype in subtypes) {
            val baseLayout = subtype.mainLayoutNameOrQwerty().substringBefore("+")
            val content = LayoutUtils.getContent(LayoutType.MAIN, baseLayout, context)
            assertTrue(content.isNotBlank(), "Empty layout content for subtype=$subtype layout=$baseLayout")
        }
    }

    @Test fun layoutsLinksInternal() {
        // Offline verification that every LayoutType folder exists in assets and resolves its default layout.
        val context = ApplicationProvider.getApplicationContext<App>()
        for (layoutType in LayoutType.entries) {
            val files = context.assets.list(layoutType.folder)?.toList().orEmpty()
            assertTrue(files.isNotEmpty(), "Expected layout assets in ${layoutType.folder}")
            val defaultPrefix = layoutType.default
            assertTrue(
                files.any { it.startsWith(defaultPrefix) },
                "Missing default layout '$defaultPrefix' in ${layoutType.folder}: $files"
            )
            val content = LayoutUtils.getContent(layoutType, defaultPrefix, context)
            assertTrue(content.isNotBlank(), "Default layout content blank for $layoutType ($defaultPrefix)")
        }
    }

    @Test fun otherLinks() {
        listOf(
            Links.DICTIONARY_URL,
            Links.GITHUB,
            Links.LICENSE,
            Links.LAYOUT_WIKI_URL,
            Links.WIKI_URL,
            Links.CUSTOM_LAYOUTS,
            Links.CUSTOM_COLORS
        ).forEach { link ->
            assertValidHttpsUrlOffline(link)
        }
    }

    private fun assertValidHttpsUrlOffline(link: String) {
        val uri = URI(link)
        assertTrue(uri.scheme == "https", "Expected https scheme in $link")
        assertTrue(!uri.host.isNullOrBlank() && uri.host.contains('.'), "Invalid host in $link")
        assertTrue(!uri.path.isNullOrBlank(), "Expected non-empty path in $link")
    }
}
