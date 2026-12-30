// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.content.Context
import androidx.core.content.edit
import helium314.keyboard.latin.ClipboardHistoryEntry
import helium314.keyboard.latin.utils.prefs
import org.json.JSONObject

/**
 * Manages `/`-trigger shortcuts (e.g. `/карта`, `/реквизиты`, `/адрес`, `/почта`, `/тел`)
 * for pinned clipboard entries so typing `/` at the start of a word surfaces 1-tap expansion pills.
 */
object ClipboardSlashSnippets {

    private const val PREF_KEY_TRIGGERS_JSON = "typeflow_pinned_slash_triggers_v1"
    private const val DISABLED_SENTINEL = "__off__"

    private val PRESET_TRIGGERS = listOf(
        "карта",
        "реквизиты",
        "адрес",
        "почта",
        "тел",
        "ссылка",
        "инн",
        "ник",
        "шаблон"
    )

    data class MatchedSnippet(
        val trigger: String,
        val entry: ClipboardHistoryEntry,
        val chipPreview: String
    )

    private fun readMap(context: Context): MutableMap<Long, String> {
        val raw = context.prefs().getString(PREF_KEY_TRIGGERS_JSON, null) ?: return HashMap()
        val out = HashMap<Long, String>()
        runCatching {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val id = k.toLongOrNull() ?: continue
                out[id] = obj.optString(k, "")
            }
        }
        return out
    }

    private fun writeMap(context: Context, map: Map<Long, String>) {
        val obj = JSONObject()
        for ((k, v) in map) {
            obj.put(k.toString(), v)
        }
        context.prefs().edit {
            putString(PREF_KEY_TRIGGERS_JSON, obj.toString())
        }
    }

    @JvmStatic
    fun inferSmartDefaultTrigger(text: String): String {
        val trimmed = text.trim()
        val onlyDigits = trimmed.filter { it.isDigit() }
        val atoms = ClipboardTextAtomizer.extractAtoms(trimmed)
        val kinds = atoms.map { it.kind }.toSet()
        val isBarePhone = (trimmed.startsWith("+") || trimmed.startsWith("8")) &&
            onlyDigits.length in 10..15 &&
            trimmed.all { it.isDigit() || it in "+-() \t" }
        return when {
            ClipboardTextAtomizer.passesLuhn(onlyDigits) ||
                ClipboardTextAtomizer.AtomKind.BANK_CARD in kinds -> {
                if (atoms.size >= 2) "реквизиты" else "карта"
            }
            ClipboardTextAtomizer.passesRussianInnChecksum(onlyDigits) -> "инн"
            ClipboardTextAtomizer.AtomKind.INN in kinds && atoms.size >= 2 -> "реквизиты"
            ClipboardTextAtomizer.AtomKind.INN in kinds -> "инн"
            trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) -> "ссылка"
            trimmed.contains('@') && !trimmed.contains(' ') && trimmed.contains('.') -> "почта"
            trimmed.startsWith("@") && !trimmed.contains(' ') -> "ник"
            isBarePhone || (ClipboardTextAtomizer.AtomKind.PHONE in kinds && trimmed.length <= 24) -> "тел"
            trimmed.contains("ул.", true) || trimmed.contains("улица", true) ||
                trimmed.contains("д.", true) || trimmed.contains("кв.", true) ||
                trimmed.contains("подъезд", true) || trimmed.contains("этаж", true) -> "адрес"
            else -> "шаблон"
        }
    }

    @JvmStatic
    fun getTriggerForPinnedEntry(context: Context, entry: ClipboardHistoryEntry): String? {
        if (!entry.isPinned || entry.filename != null || entry.text.isNullOrBlank()) return null
        val saved = readMap(context)[entry.id]
        if (saved == DISABLED_SENTINEL) return null
        if (!saved.isNullOrBlank()) return saved
        return inferSmartDefaultTrigger(entry.text)
    }

    @JvmStatic
    fun cycleTriggerForPinnedEntry(context: Context, entry: ClipboardHistoryEntry): String? {
        if (!entry.isPinned || entry.filename != null || entry.text.isNullOrBlank()) return null
        val map = readMap(context)
        val cur = getTriggerForPinnedEntry(context, entry)
        val next: String = if (cur == null) {
            inferSmartDefaultTrigger(entry.text)
        } else {
            val idx = PRESET_TRIGGERS.indexOf(cur)
            if (idx < 0) {
                PRESET_TRIGGERS.first()
            } else if (idx == PRESET_TRIGGERS.lastIndex) {
                DISABLED_SENTINEL
            } else {
                PRESET_TRIGGERS[idx + 1]
            }
        }
        map[entry.id] = next
        writeMap(context, map)
        return if (next == DISABLED_SENTINEL) null else next
    }

    /**
     * Extracts active `/query` right before the cursor (at field start or preceded by whitespace).
     * Never matches URLs (`https://`), dates (`30/12`), or paths (`src/main`).
     */
    @JvmStatic
    fun extractActiveSlashQuery(textBeforeCursor: CharSequence?): String? {
        if (textBeforeCursor == null || textBeforeCursor.isEmpty()) return null
        val s = textBeforeCursor.toString()
        val slashIdx = s.lastIndexOf('/')
        if (slashIdx < 0) return null
        if (slashIdx > 0) {
            val prev = s[slashIdx - 1]
            if (!prev.isWhitespace()) return null
        }
        val query = s.substring(slashIdx + 1)
        if (query.length > 18) return null
        if (query.any { !(it.isLetterOrDigit() || it == '_' || it == '-') }) return null
        return query
    }

    @JvmStatic
    fun findMatchingSnippets(
        context: Context,
        allEntries: List<ClipboardHistoryEntry>,
        query: String
    ): List<MatchedSnippet> {
        val pinnedTexts = allEntries.filter { it.isPinned && it.filename == null && !it.text.isNullOrBlank() }
        if (pinnedTexts.isEmpty()) return emptyList()

        val map = readMap(context)
        val usedTriggers = HashSet<String>()
        val resolved = ArrayList<Pair<String, ClipboardHistoryEntry>>()

        for (entry in pinnedTexts) {
            val rawSaved = map[entry.id]
            if (rawSaved == DISABLED_SENTINEL) continue
            val base = if (!rawSaved.isNullOrBlank()) rawSaved else inferSmartDefaultTrigger(entry.text!!)
            var candidate = base
            var suffix = 2
            while (!usedTriggers.add(candidate)) {
                candidate = "$base$suffix"
                suffix++
            }
            resolved.add(candidate to entry)
        }

        val qLower = query.lowercase()
        return resolved.filter { (trig, entry) ->
            qLower.isEmpty() ||
                trig.lowercase().startsWith(qLower) ||
                (qLower.length >= 2 && entry.text!!.lowercase().contains(qLower))
        }.take(4).map { (trig, entry) ->
            val single = entry.text!!.replace(Regex("\\s+"), " ").trim()
            val preview = if (trig == "карта" && single.filter { it.isDigit() }.length in 16..19) {
                val d = single.filter { it.isDigit() }
                "${d.take(4)} ••${d.takeLast(4)}"
            } else {
                single.take(20) + if (single.length > 20) "…" else ""
            }
            MatchedSnippet(trig, entry, "/$trig · $preview")
        }
    }
}
