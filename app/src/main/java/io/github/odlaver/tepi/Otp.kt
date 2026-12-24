package io.github.odlaver.tepi

// One-time codes in any notification
object Otp {
    private val words = Regex("(?i)(otp|kode|code|c[oó]digo|verifikasi|verification|verify|token|passcode|one[- ]?time|2fa|autentikasi|authentication|aktivasi|activation)")
    // 4-8 digits, or split 3+3
    private val digits = Regex("(?<![\\d+])(?<!\\d[.,:/])(\\d{3}[- ]\\d{3}|\\d{4,8})(?!\\d|[.,:/]\\d|%)")
    private val money = Regex("(?i)(rp\\.?|idr|usd|\\$|€)\\s?[\\d.,]+")
    private val phone = Regex("(\\+?62|0)8\\d{2}[- ]?\\d{3,4}[- ]?\\d{3,4}")

    // Chat apps: people type "code 2001" or "token 123456" in groups all day
    // Also offered in the laptop's message filter (PcApps)
    val chatApps = setOf(
        "org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.plus", "org.thunderdog.challegram",
        "com.whatsapp", "com.whatsapp.w4b", "com.discord", "com.Slack", "com.microsoft.teams",
        "jp.naver.line.android", "com.instagram.android", "com.facebook.orca", "com.facebook.katana",
        "com.twitter.android", "org.thoughtcrime.securesms", "com.viber.voip", "com.zhiliaoapp.musically"
    )
    // Official service senders inside those apps
    private val officialSender = Regex("(?i)^(telegram|whatsapp|discord|line|signal|instagram|facebook|viber)( notifications?)?$")
    // Phrasing real one-time codes use; plain "code" or "token" is not enough in a chat
    private val strong = Regex("(?i)(kode (otp|verifikasi|login|masuk|keamanan|aktivasi)|otp|login code|verification code|security code|one[- ]?time (code|password)|jangan (berikan|bagikan|beritahu)|do not (give|share)|don't (give|share)|never share)")

    // pkg and title: stricter rules for chat apps, see chatApps
    fun find(text: String, pkg: String = "", title: String = ""): String? {
        if (pkg in chatApps && !officialSender.matches(title.trim()) && !strong.containsMatchIn(text)) return null
        return find(text)
    }

    fun find(text: String): String? {
        if (!words.containsMatchIn(text)) return null
        // Money and phone numbers are never codes
        val clean = phone.replace(money.replace(text, " "), " ")
        val keys = words.findAll(clean).map { it.range.first }.toList()
        if (keys.isEmpty()) return null
        var best: String? = null
        var bestGap = Int.MAX_VALUE
        for (m in digits.findAll(clean)) {
            val code = m.value.replace("-", "").replace(" ", "")
            if (code.length !in 4..8) continue
            val gap = keys.minOf { kotlin.math.abs(it - m.range.first) }
            // A year unless right by the keyword
            if (code.length == 4 && (code.startsWith("19") || code.startsWith("20")) && gap > 12) continue
            if (gap <= 90 && gap < bestGap) { best = code; bestGap = gap }
        }
        return best
    }
}
