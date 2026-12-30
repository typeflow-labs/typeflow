// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import helium314.keyboard.latin.ClipboardHistoryManager

/**
 * 100% offline text entity extractor ("Атомайзер реквизитов") & broken PDF line-wrap reflower.
 * Validates bank cards via Luhn checksum and 10/12-digit Russian INN via FNS checksum weights
 * so random numbers never produce false-positive chips.
 */
object ClipboardTextAtomizer {

    enum class AtomKind {
        BANK_CARD,
        PHONE,
        OTP_CODE,
        CLEAN_URL,
        EMAIL,
        INN,
        IP_HOST,
        HANDLE
    }

    data class ExtractedAtom(
        val kind: AtomKind,
        val chipLabel: String,
        val textToCommit: String
    )

    private val CARD_CANDIDATE_REGEX = Regex("(?<!\\d)(?:\\d{4}[\\s\\-–]?){3}\\d{4}(?!\\d)|(?<!\\d)\\d{16,19}(?!\\d)")
    private val RU_PHONE_REGEX = Regex("(?<!\\d)(?:\\+7|8)[\\s\\-()]*\\d{3}[\\s\\-()]*\\d{3}[\\s\\-]*\\d{2}[\\s\\-]*\\d{2}(?!\\d)")
    private val INTL_PHONE_REGEX = Regex("(?<!\\d)\\+\\d{1,3}[\\s\\-()]*\\d{2,4}[\\s\\-()]*\\d{3}[\\s\\-]*\\d{2,4}(?!\\d)")
    private val URL_IN_TEXT_REGEX = Regex("https?://[^\\s<>\"'«»]+", RegexOption.IGNORE_CASE)
    private val EMAIL_IN_TEXT_REGEX = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,12}")
    private val INN_CANDIDATE_REGEX = Regex("(?<!\\d)(\\d{10}|\\d{12})(?!\\d)")
    private val IP_PORT_REGEX = Regex("(?<!\\d)((?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{2,5})?)(?!\\d)")
    private val HANDLE_REGEX = Regex("(?<![A-Za-z0-9._%+\\-])@([A-Za-z][A-Za-z0-9_]{3,31})\\b")
    private val PICKUP_OR_OTP_KEYWORD_REGEX = Regex(
        "(?:код|парол|подтвержд|выдач|заказ|сдэк|cdek|ozon|озон|wb|вайлдбер|посылк|пин|code|otp|pin|sms|смс)",
        RegexOption.IGNORE_CASE
    )
    private val SHORT_CODE_REGEX = Regex("(?<!\\d)(\\d{4,8}|\\d{3}-\\d{3}|\\d{4}-\\d{4})(?!\\d)")

    @JvmStatic
    fun passesLuhn(digits: String): Boolean {
        if (digits.length !in 16..19 || !digits.all { it.isDigit() }) return false
        // Reject trivial all-same digits like 0000000000000000
        if (digits.toSet().size == 1) return false
        var sum = 0
        var alternate = false
        for (i in digits.length - 1 downTo 0) {
            var n = digits[i] - '0'
            if (alternate) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            alternate = !alternate
        }
        return sum % 10 == 0
    }

    @JvmStatic
    fun passesRussianInnChecksum(digits: String): Boolean {
        if (!digits.all { it.isDigit() } || digits.startsWith("00")) return false
        fun weightedMod(weights: IntArray): Int {
            var s = 0
            for (i in weights.indices) s += (digits[i] - '0') * weights[i]
            return (s % 11) % 10
        }
        return when (digits.length) {
            10 -> {
                val c10 = weightedMod(intArrayOf(2, 4, 10, 3, 5, 9, 4, 6, 8))
                c10 == (digits[9] - '0')
            }
            12 -> {
                val c11 = weightedMod(intArrayOf(7, 2, 4, 10, 3, 5, 9, 4, 6, 8))
                val c12 = weightedMod(intArrayOf(3, 7, 2, 4, 10, 3, 5, 9, 4, 6, 8))
                c11 == (digits[10] - '0') && c12 == (digits[11] - '0')
            }
            else -> false
        }
    }

    @JvmStatic
    fun normalizePhoneDigits(rawPhone: String): String {
        val hasPlus = rawPhone.trimStart().startsWith("+")
        val digits = rawPhone.filter { it.isDigit() }
        if (digits.length == 11 && digits.startsWith("8") && !hasPlus) {
            return "+7" + digits.substring(1)
        }
        if (digits.length == 11 && digits.startsWith("7")) {
            return "+$digits"
        }
        return if (hasPlus) "+$digits" else digits
    }

    private fun formatCompactPhoneLabel(normalized: String): String {
        val d = normalized.removePrefix("+")
        return if (d.length == 11 && d.startsWith("7")) {
            "+7 ${d.substring(1, 4)} ${d.substring(4, 7)}-${d.substring(7, 9)}-${d.substring(9, 11)}"
        } else {
            normalized.take(18)
        }
    }

    @JvmStatic
    fun extractAtoms(rawText: String): List<ExtractedAtom> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()

        val found = ArrayList<ExtractedAtom>()
        val seenCommit = HashSet<String>()
        val occupiedRanges = ArrayList<IntRange>()

        fun overlapsOccupied(range: IntRange): Boolean {
            return occupiedRanges.any { r -> range.first <= r.last && range.last >= r.first }
        }

        fun addAtom(kind: AtomKind, label: String, commit: String, range: IntRange? = null) {
            if (commit.isBlank() || !seenCommit.add(commit)) return
            if (range != null) occupiedRanges.add(range)
            found.add(ExtractedAtom(kind, label, commit))
        }

        // 1. Bank cards (16..19 digits, Luhn-verified)
        for (m in CARD_CANDIDATE_REGEX.findAll(trimmed)) {
            val digits = m.value.filter { it.isDigit() }
            if (passesLuhn(digits)) {
                val label = "Карта ${digits.take(4)}…${digits.takeLast(4)}"
                addAtom(AtomKind.BANK_CARD, label, digits, m.range)
            }
        }

        // 2. URLs (with automatic tracking-parameter stripping)
        for (m in URL_IN_TEXT_REGEX.findAll(trimmed)) {
            val rawUrl = m.value.trimEnd('.', ',', ';', ')', ']', '!')
            val cleanUrl = ClipboardHistoryManager.cleanTrackingUrl(rawUrl)
            val compact = ClipboardHistoryManager.formatCompactUrlChip(cleanUrl).take(22)
            val label = if (cleanUrl != rawUrl) "Чистая · $compact" else compact
            addAtom(AtomKind.CLEAN_URL, label, cleanUrl, m.range)
        }

        // 3. Emails
        for (m in EMAIL_IN_TEXT_REGEX.findAll(trimmed)) {
            if (overlapsOccupied(m.range)) continue
            val email = m.value
            addAtom(AtomKind.EMAIL, email.take(26), email, m.range)
        }

        // 4. Phones (RU & International)
        for (m in RU_PHONE_REGEX.findAll(trimmed)) {
            if (overlapsOccupied(m.range)) continue
            val norm = normalizePhoneDigits(m.value)
            addAtom(AtomKind.PHONE, formatCompactPhoneLabel(norm), norm, m.range)
        }
        for (m in INTL_PHONE_REGEX.findAll(trimmed)) {
            if (overlapsOccupied(m.range)) continue
            val norm = normalizePhoneDigits(m.value)
            if (norm.length in 10..16) {
                addAtom(AtomKind.PHONE, norm, norm, m.range)
            }
        }

        // 5. IPv4(:Port)
        for (m in IP_PORT_REGEX.findAll(trimmed)) {
            if (overlapsOccupied(m.range)) continue
            val ipPort = m.groupValues[1]
            val ipPart = ipPort.substringBefore(':')
            val octetsOk = ipPart.split('.').all { it.toIntOrNull() in 0..255 }
            if (octetsOk) {
                addAtom(AtomKind.IP_HOST, "IP $ipPort", ipPort, m.range)
            }
        }

        // 6. Russian INN (10 or 12 digits passing official FNS checksum)
        for (m in INN_CANDIDATE_REGEX.findAll(trimmed)) {
            if (overlapsOccupied(m.range)) continue
            val digits = m.groupValues[1]
            if (passesRussianInnChecksum(digits)) {
                addAtom(AtomKind.INN, "ИНН $digits", digits, m.range)
            }
        }

        // 7. OTP / Pickup codes when context keywords exist
        if (PICKUP_OR_OTP_KEYWORD_REGEX.containsMatchIn(trimmed)) {
            for (m in SHORT_CODE_REGEX.findAll(trimmed)) {
                if (overlapsOccupied(m.range)) continue
                val code = m.groupValues[1]
                val asInt = code.toIntOrNull()
                if (code.length == 4 && asInt != null && asInt in 1995..2035) continue
                addAtom(AtomKind.OTP_CODE, "Код $code", code, m.range)
            }
        }

        // 8. Telegram / social @handles
        for (m in HANDLE_REGEX.findAll(trimmed)) {
            if (overlapsOccupied(m.range)) continue
            val handle = "@${m.groupValues[1]}"
            addAtom(AtomKind.HANDLE, handle, handle, m.range)
        }

        // If the entire clip is already identical to the single extracted atom, omit redundant chip
        if (found.size == 1 && found[0].textToCommit == trimmed) {
            return emptyList()
        }
        return found.take(6)
    }

    /**
     * Detects torn single line-breaks copied from PDFs or narrow columns while preserving intentional lists.
     */
    @JvmStatic
    fun hasBrokenPdfLineBreaks(rawText: String): Boolean {
        if (!rawText.contains('\n')) return false
        val lines = rawText.trim().lines()
        if (lines.size < 3) return false
        var joinablePairs = 0
        for (i in 0 until lines.size - 1) {
            val cur = lines[i].trim()
            val nxt = lines[i + 1].trim()
            if (cur.isEmpty() || nxt.isEmpty()) continue
            if (nxt.startsWith("-") || nxt.startsWith("•") || nxt.startsWith("*") || nxt.matches(Regex("^\\d+[.)].*"))) {
                continue
            }
            val endsSentence = cur.endsWith('.') || cur.endsWith('!') || cur.endsWith('?') || cur.endsWith(':') || cur.endsWith(';')
            val endsHyphen = cur.endsWith('-') || cur.endsWith('‐') || cur.endsWith('‑')
            if (endsHyphen || (!endsSentence && nxt.first().isLetter())) {
                joinablePairs++
            }
        }
        return joinablePairs >= 2
    }

    @JvmStatic
    fun reflowBrokenPdfLines(rawText: String): String {
        val normalized = rawText.replace("\r\n", "\n").replace('\r', '\n').trim()
        // 1. Heal hyphenated word splits across lines (`алго-\nритм` -> `алгоритм`)
        val dehyphenated = normalized.replace(
            Regex("([А-Яа-яЁёA-Za-z])[-‐‑][ \\t]*\\n[ \\t]*([а-яёa-z])"),
            "$1$2"
        )
        // 2. Preserve double-newline paragraph breaks and list items; join mid-sentence wraps
        val paragraphs = dehyphenated.split(Regex("\\n\\s*\\n"))
        return paragraphs.joinToString("\n\n") { para ->
            val lines = para.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return@joinToString ""
            val sb = StringBuilder(lines[0])
            for (i in 1 until lines.size) {
                val nxt = lines[i]
                val isBullet = nxt.startsWith("-") || nxt.startsWith("•") || nxt.startsWith("*") || nxt.matches(Regex("^\\d+[.)]\\s+.*"))
                if (isBullet) {
                    sb.append('\n').append(nxt)
                } else {
                    sb.append(' ').append(nxt)
                }
            }
            sb.toString().replace(Regex(" {2,}"), " ")
        }
    }
}
