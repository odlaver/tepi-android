package io.github.odlaver.tepi

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.LinearLayout

// Which apps' messages go to the laptop; codes follow their own switch
class PcApps : Page() {
    private class App(val pkg: String, val name: String) { var tile: View? = null }

    override fun build() {
        header(getString(R.string.pc_notif_apps))
        note(getString(R.string.pc_notif_apps_sub))
        val state = small(getString(R.string.apps_loading)).apply {
            setPadding(dpi(16f), dpi(20f), dpi(16f), 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        col.addView(state)
        work({ names() }) { all ->
            col.removeView(state)
            if (all.isEmpty()) { note(getString(R.string.pc_notif_apps_none)); return@work }
            val g = group()
            val apps = all.map { a ->
                val tile = View(this).apply { background = GradientDrawable().apply { setColor(fill); cornerRadius = dp(10f) } }
                a.tile = tile
                toggle(g, a.name, null, PcFilter.allowed(prefs, a.pkg), lead = tile, key = a.pkg) { PcFilter.set(prefs, a.pkg, it) }
                a
            }
            Thread { draw(apps) }.start()
        }
    }

    // Seen sending messages, plus chat apps that are installed
    private fun names(): List<App> {
        val pm = packageManager
        return (PcFilter.seen(prefs) + Otp.chatApps).distinct().mapNotNull { pkg ->
            try { App(pkg, pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()) } catch (_: Exception) { null }
        }.filter { it.pkg != packageName }.sortedBy { it.name.lowercase() }
    }

    private fun draw(all: List<App>) {
        val px = dpi(34f)
        for (a in all) {
            if (isDestroyed) return
            val art = try {
                val icon = packageManager.getApplicationIcon(a.pkg)
                val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                icon.setBounds(0, 0, px, px)
                icon.draw(Canvas(b))
                BitmapDrawable(resources, b)
            } catch (_: Exception) { continue }
            runOnUiThread { a.tile?.background = art }
        }
    }
}

// Message apps kept off the laptop, and apps seen sending messages
object PcFilter {
    private const val BLOCK = "pc.notifs.block"
    private const val SEEN = "pc.notifs.seen"

    fun allowed(p: Prefs, pkg: String) = pkg !in blocked(p)

    fun blocked(p: Prefs): Set<String> = try { p.sp.getStringSet(BLOCK, emptySet()) ?: emptySet() } catch (_: ClassCastException) { emptySet() }

    fun set(p: Prefs, pkg: String, on: Boolean) {
        val s = HashSet(blocked(p))
        if (on) s.remove(pkg) else s.add(pkg)
        p.sp.edit().putStringSet(BLOCK, s).apply()
    }

    fun seen(p: Prefs): Set<String> = try { p.sp.getStringSet(SEEN, emptySet()) ?: emptySet() } catch (_: ClassCastException) { emptySet() }

    fun saw(p: Prefs, pkg: String) {
        val s = seen(p)
        if (pkg in s || s.size >= 100) return
        p.sp.edit().putStringSet(SEEN, HashSet(s).apply { add(pkg) }).apply()
    }
}
