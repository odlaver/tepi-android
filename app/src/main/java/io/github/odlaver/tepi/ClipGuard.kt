package io.github.odlaver.tepi

import android.content.ClipData
import kotlin.math.ln

// Keeps passwords and keys on this phone; same rules as the laptop
object ClipGuard {
    private val known = Regex(
        "-----BEGIN [A-Z ]*PRIVATE KEY-----|(?<![A-Za-z0-9])(gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{40,}|glpat-[A-Za-z0-9_\\-]{20,}|xox[abposr]-[A-Za-z0-9\\-]{10,}" +
            "|sk-[A-Za-z0-9_\\-]{20,}|sk_(live|test)_[A-Za-z0-9]{20,}|rk_live_[A-Za-z0-9]{20,}|(AKIA|ASIA)[0-9A-Z]{16}|AIza[0-9A-Za-z_\\-]{35}|ya29\\.[0-9A-Za-z_\\-]{20,}" +
            "|npm_[A-Za-z0-9]{36}|pypi-[A-Za-z0-9_\\-]{50,}|hf_[A-Za-z0-9]{30,}|gsk_[A-Za-z0-9]{40,}" +
            "|eyJ[A-Za-z0-9_\\-]{10,}\\.eyJ[A-Za-z0-9_\\-]{10,}\\.[A-Za-z0-9_\\-]{10,})")
    private val urlLogin = Regex("(?<![a-z0-9+.\\-])[a-z][a-z0-9+.\\-]{0,15}://[^\\s/:@]{1,200}:[^\\s/@]{1,200}@", RegexOption.IGNORE_CASE)
    private val urlKey = Regex("[?&](access_token|id_token|refresh_token|api_?key|token|sig|signature|password|passwd|secret|client_secret|x-amz-signature)=[^&\\s#]{8,}", RegexOption.IGNORE_CASE)
    private val bearer = Regex("\\b(bearer|basic)\\s+[A-Za-z0-9\\-._~+/]{20,}=*", RegexOption.IGNORE_CASE)
    // KEY=value lines, as in .env files
    private val assign = Regex(
        "^[ \\t]*(export[ \\t]+|set[ \\t]+)?[\\w.\\-]{0,40}(pass(word|wd)?|pwd|secret|token|api[_\\-]?key|access[_\\-]?key|private[_\\-]?key|auth|credential)s?[\\w.\\-]{0,40}[\"']?\\s*[:=]\\s*[\"']?([^\\s\"'()\\[\\]{}<>;,]{8,})[\"']?\\s*[;,]?\\s*$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
    // Bare key with a known start
    private val prefixed = Regex("^(sk-|sk_|rk_|pk_live_|gh[pousr]_|github_pat_|glpat-|xox[a-z]?-|AKIA|ASIA|eyJ|AIza|ya29\\.|hf_|npm_|gsk_)[A-Za-z0-9_\\-.=+/]{8,}$")
    private val email = Regex("^[^@\\s]+@[^@\\s]+\\.[A-Za-z]{2,}$")

    // Android 13+: the copying app marked it (passwords, codes)
    fun sensitive(c: ClipData?): Boolean = try {
        c?.description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
    } catch (_: Exception) { false }

    fun risky(text: String): Boolean {
        if (text.isEmpty()) return false
        val s = if (text.length > 20000) text.substring(0, 20000) else text
        if (known.containsMatchIn(s) || urlLogin.containsMatchIn(s) || urlKey.containsMatchIn(s) || bearer.containsMatchIn(s)) return true
        if (assign.findAll(s).any { randomish(it.groupValues[4]) }) return true
        val t = s.trim()
        if (t.length < 8 || t.length > 200 || t.any { it == ' ' || it == '\t' || it == '\r' || it == '\n' }) return false
        if (prefixed.matches(t)) return true
        if (t.contains("://") || t.contains('\\') || t.startsWith("/") || t.startsWith("~") || t.startsWith("www.", true) || email.matches(t)) return false
        if (t.length > 2 && t[1] == ':') return false
        var lower = 0; var upper = 0; var digit = 0; var symbol = 0; var hex = 0
        for (ch in t) {
            when (ch) {
                in 'a'..'z' -> { lower++ }
                in 'A'..'Z' -> { upper++ }
                in '0'..'9' -> { digit++ }
                else -> { if (ch != '_' && ch != '-' && ch != '.') symbol++ }
            }
            if (ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' || ch == '-') hex++
        }
        // Long hex: keys, UUIDs
        if (hex == t.length) return t.length >= 32 && digit > 0
        // Short password: every kind of character
        if (t.length <= 64 && lower > 0 && upper > 0 && digit > 0 && symbol > 0) return true
        if (t.length < 16 || t.length > 128 || lower + upper == 0 || digit == 0) return false
        val e = entropy(t)
        return if (lower > 0 && upper > 0) e >= 3.0 else t.length >= 24 && e >= 3.5
    }

    private fun randomish(v: String): Boolean {
        if (v.any { it.isLetter() } && v.any { it.isDigit() }) return true
        return v.length >= 20 && !v.contains('.') && entropy(v) >= 3.5
    }

    private fun entropy(s: String): Double {
        val count = HashMap<Char, Int>()
        for (ch in s) count[ch] = (count[ch] ?: 0) + 1
        var e = 0.0
        for (n in count.values) { val q = n.toDouble() / s.length; e -= q * ln(q) / ln(2.0) }
        return e
    }
}
