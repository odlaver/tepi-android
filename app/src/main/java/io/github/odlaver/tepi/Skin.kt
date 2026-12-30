package io.github.odlaver.tepi

import android.graphics.Color

// Fixed accents, null for the rest
fun accentOf(name: String, dark: Boolean): Int? = when (name) {
    "green" -> if (dark) Color.rgb(48, 209, 88) else Color.rgb(36, 138, 61)
    "blue" -> if (dark) Color.rgb(100, 170, 255) else Color.rgb(0, 88, 208)
    "orange" -> if (dark) Color.rgb(255, 170, 60) else Color.rgb(178, 80, 0)
    "pink" -> if (dark) Color.rgb(255, 120, 170) else Color.rgb(196, 30, 100)
    else -> null
}

// Colours shared by the island and previews
class Skin(private val prefs: Prefs, night: Boolean, private val material: String = prefs.material) {
    private val tinted = prefs.tint == "custom"

    // 0.18: white and black read alike
    val dark = if (tinted) Color.luminance(prefs.tintColor) < 0.18f else when (prefs.theme) { "light" -> false; "auto" -> night; else -> true }

    private val base = when {
        tinted -> prefs.tintColor or 0xFF000000.toInt()
        material == "frost" -> if (dark) Color.rgb(46, 46, 50) else Color.rgb(226, 226, 230)
        dark -> Color.BLACK
        else -> Color.rgb(248, 248, 250)
    }

    private val panelBase = if (prefs.panelTint == "custom") prefs.panelTintColor or 0xFF000000.toInt() else base
    private val panelDark = if (prefs.panelTint == "custom") Color.luminance(panelBase) < 0.18f else dark
    val islandColor get() = base

    // Open panels are denser than pills
    private val panel = (DENSE + (100 - DENSE) * (prefs.opacity - 60) / 40f) / 100f

    fun dress(ui: Ui, glass: Glass) {
        surface(ui, dark, base)
        glass.style(dark, base, panelDark, panelBase, material, panel)
    }

    fun island(ui: Ui) {
        if (ui.dark != dark || ui.surface != base) surface(ui, dark, base)
    }

    fun panel(ui: Ui): Boolean {
        if (ui.dark == panelDark && ui.surface == panelBase) return false
        surface(ui, panelDark, panelBase)
        return true
    }

    private fun surface(ui: Ui, dark: Boolean, base: Int) {
        ui.restyle(dark, base, Color.WHITE, prefs.widthDp, prefs.radiusDp, Glass.worst(dark, base, material, panel))
        // Readable even over the worst wallpaper
        val behind = Tint.mix(base, if (dark) Color.WHITE else Color.BLACK, 1f - prefs.opacity / 100f)
        ui.accent = when (prefs.accent) {
            "cover" -> ui.coverAccent()?.let { Tint.readable(it, behind) } ?: ui.ink
            "custom" -> Tint.readable(prefs.accentColor, behind)
            else -> accentOf(prefs.accent, dark) ?: ui.ink
        }
    }

    private companion object {
        const val DENSE = 94
    }
}
