package io.github.odlaver.tepi

// Virtual account and tracking numbers
object PayNumber {
    enum class Kind { Va, Resi }
    class Hit(val kind: Kind, val number: String, val range: IntRange)

    private const val BANKS = "bca|bni|bri|mandiri|bsi|btn|cimb(?:\\s*niaga)?|permata|danamon|maybank|mega|bjb|jago|seabank"
    private const val VA = "virtual\\s*account|(?:no(?:mor|mer)?(?:\\.\\s*|\\s+)|kode\\s+)(?:va|v\\.a\\.)|va\\s+(?:number|no\\b|code)|va(?=\\s+(?:$BANKS)\\b)|briva"
    private const val RESI = "(?:no)?resi|awb|tracking"
    // Only these may precede the number
    private const val FILLER = "$BANKS|bank|syariah|jne|j&t|jnt|sicepat|anteraja|ninja|xpress|express|tiki|pos|indonesia|spx|shopee|lion|parcel|wahana|cargo|id|gosend|" +
        "anda|kamu|mu|nya|your|is|are|adalah|yaitu|va|number|num|no|nomor|nomer|code|kode|pembayaran|bayar|tujuan|payment|pesanan|order|paket|package|pengiriman|kiriman|shipment"
    private const val GAP = "((?i:[\\s:=#.,()\\[\\]|*_>–\\-]|(?:$FILLER)(?![A-Za-z0-9]))*+)(?<!\\*\\*)"

    private val va = pattern(VA, "\\d++(?:[- ](?!\\d+[.,:/]\\d)\\d{3,}+)*+")
    private val resi = pattern(RESI, "[A-Z0-9]++")
    // Masked, cut off, or part of something longer
    private val cut = Regex("^(?:[A-Za-z0-9]|[.,:/]\\d|\\*\\*|•|…|\\.\\.|%)")
    private val phone = Regex("(?:08|628)\\d{8,11}")

    private fun pattern(key: String, number: String) = Regex("(?<![A-Za-z0-9])(?i:$key)(?i:nya|mu|ku)?+(?![A-Za-z])$GAP($number)")

    fun find(text: String): Hit? = all(text).minByOrNull { it.range.first }

    // Text without them, for code search
    fun strip(text: String): String = all(text).fold(StringBuilder(text)) { s, h ->
        for (i in h.range) s.setCharAt(i, ' ')
        s
    }.toString()

    private fun all(text: String) = (va.findAll(text).mapNotNull { hit(Kind.Va, it, text) } + resi.findAll(text).mapNotNull { hit(Kind.Resi, it, text) }).toList()

    private fun hit(kind: Kind, m: MatchResult, text: String): Hit? {
        val found = m.groups[2] ?: return null
        if (m.groupValues[1].length > 40) return null
        var raw = found.value
        // A long first group is complete
        if (kind == Kind.Va && raw.takeWhile { it.isDigit() }.length >= 10) raw = raw.takeWhile { it.isDigit() }
        val start = found.range.first
        val rest = text.substring(start + raw.length)
        if (cut.containsMatchIn(rest) || kind == Kind.Resi && rest.startsWith("-")) return null
        val number = raw.filter { it != ' ' && it != '-' }
        val fits = if (kind == Kind.Va) number.length in 8..19 else number.length in 8..20 && number.count { it.isDigit() } >= 6
        if (!fits || phone.matches(number)) return null
        return Hit(kind, number, start until start + raw.length)
    }
}
