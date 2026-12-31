package io.github.odlaver.tepi

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.graphics.RectF
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.DisplayCutout
import android.view.Surface
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.min

private const val NO_MOVE = 0x40

// Android slides moved windows, shaking what's inside
@SuppressLint("SoonBlockedPrivateApi")
fun WindowManager.LayoutParams.steady() {
    if (Build.VERSION.SDK_INT >= 34) { setCanPlayMoveAnimation(false); return }
    try {
        val f = WindowManager.LayoutParams::class.java.getField("privateFlags")
        f.setInt(this, f.getInt(this) or NO_MOVE)
    } catch (_: Exception) { }
}

// Size, camera, and bars this rotation
class Screen(private val view: View, private val display: Display, private val ui: Ui, private val prefs: Prefs, private val trusted: Boolean) {
    private val wm = view.context.getSystemService(WindowManager::class.java)
    private val real = DisplayMetrics()
    private val usable = DisplayMetrics()

    var w = 0f
        private set
    var h = 0f
        private set
    var rotation = -1
        private set

    // Tablet or open foldable
    var big = false
        private set

    // Camera on the current top edge
    var lens = false
        private set
    val landscape get() = w > h

    // The system's own pill sits below
    private val rival = Oem.island(view.context)
    val shared get() = rival && lens && !landscape

    // Some displays have no status bar
    var barKnown = false
        private set
    private var seenBar = false
    private var bar = 0f
    var statusVisible: Boolean? = null
        private set

    val notchAtEdge
        get() = prefs.notchMode && prefs.panelStyle != "floating" && prefs.idleShape == "pill" && (trusted || statusVisible == false)

    // System bars and side cutouts
    var left = 0f
        private set
    var right = 0f
        private set
    var below = 0f
        private set

    val hole = RectF()
    val sysHole = RectF()
    val pill = RectF()
    val rest = RectF()
    var statusBottom = 0f
        private set
    var wingBase = 0f
        private set

    fun measure() {
        display.getRealMetrics(real)
        w = real.widthPixels.toFloat()
        h = real.heightPixels.toFloat()
        if (Build.VERSION.SDK_INT >= 30) fromWindow()
        rotation = display.rotation
        big = view.resources.configuration.smallestScreenWidthDp >= BIG_DP
        val cut = cutout()
        bars(cut)
        val found = camera(cut)
        lens = found != null
        if (found != null) onLens(found) else floating(cut)
        calibrate(cut)
        shape(cut)
        if (!trusted && !notchAtEdge) belowStatusBar(cut)
    }

    // Lags right after a turn
    @TargetApi(30)
    private fun fromWindow() {
        val b = try { wm.maximumWindowMetrics.bounds } catch (_: Exception) { return }
        if (b.isEmpty || b.width() > b.height() != w > h) return
        w = b.width().toFloat()
        h = b.height().toFloat()
    }

    // Rotation, resolution, or fold changed since measuring
    fun moved(): Boolean {
        display.getRealMetrics(usable)
        return display.rotation != rotation || usable.widthPixels != real.widthPixels || usable.heightPixels != real.heightPixels
    }

    // A visible bar proves one exists
    fun sawBar() { seenBar = true; barKnown = true }

    fun statusBar(visible: Boolean) = (statusVisible != visible).also { statusVisible = visible }

    // Android 9 counts from the window
    private val pie = RectF()
    private var pieAt = -1

    fun learn(): Boolean {
        if (Build.VERSION.SDK_INT != 28 || pieAt == display.rotation) return false
        val cut = view.rootWindowInsets?.displayCutout ?: return false
        val at = IntArray(2)
        view.getLocationOnScreen(at)
        val out = RectF()
        for (r in cut.boundingRects) if (!r.isEmpty && r.top + at[1] <= 0) out.union(RectF(r).apply { offset(at[0].toFloat(), at[1].toFloat()) })
        if (out.isEmpty) return false
        pie.set(out)
        pieAt = display.rotation
        return true
    }

    private fun cutout(): DisplayCutout? = when {
        Build.VERSION.SDK_INT >= 29 -> display.cutout
        Build.VERSION.SDK_INT == 28 -> view.rootWindowInsets?.displayCutout
        else -> null
    }

    private fun bars(cut: DisplayCutout?) {
        left = 0f; right = 0f; below = 0f; bar = 0f
        val known = Build.VERSION.SDK_INT >= 30 && fromInsets()
        if (!known) fromResources(cut)
        if (Build.VERSION.SDK_INT >= 28 && cut != null) {
            left = max(left, cut.safeInsetLeft.toFloat())
            right = max(right, cut.safeInsetRight.toFloat())
            below = max(below, cut.safeInsetBottom.toFloat())
        }
        barKnown = seenBar || bar > 0f
    }

    @TargetApi(30)
    private fun fromInsets(): Boolean {
        val ins = try { wm.maximumWindowMetrics.windowInsets } catch (_: Exception) { return false }
        bar = ins.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top.toFloat()
        val nav = ins.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
        left = nav.left.toFloat(); right = nav.right.toFloat(); below = nav.bottom.toFloat()
        return true
    }

    // Android 8 to 10
    @Suppress("DEPRECATION")
    private fun fromResources(cut: DisplayCutout?) {
        bar = (if (landscape) dimen("status_bar_height_landscape") else 0f).takeIf { it > 0f } ?: dimen("status_bar_height")
        display.getMetrics(usable)
        val top = if (Build.VERSION.SDK_INT >= 28) cut?.safeInsetTop ?: 0 else 0
        val side = max(0f, w - usable.widthPixels)
        below = max(0f, h - usable.heightPixels - top)
        if (rotation == Surface.ROTATION_270) left = side else right = side
    }

    private fun dimen(name: String): Float {
        val id = view.resources.getIdentifier(name, "dimen", "android")
        return if (id != 0) view.resources.getDimensionPixelSize(id).toFloat() else 0f
    }

    // Cutout Android assigns to the top edge
    private fun camera(cut: DisplayCutout?): RectF? {
        if (Build.VERSION.SDK_INT == 28) return if (pieAt == display.rotation) RectF(pie) else null
        if (Build.VERSION.SDK_INT < 29 || cut == null) return null
        val out = RectF(cut.boundingRectTop)
        if (out.isEmpty) return null
        if (Build.VERSION.SDK_INT >= 31) cut.cutoutPath?.let { p ->
            val b = RectF()
            p.computeBounds(b, true)
            if (b.intersect(out)) out.set(b)
        }
        return out
    }

    private fun onLens(found: RectF) {
        hole.set(found)
        // Strip from the edge, hole inside
        if (hole.top <= 1f && hole.height() > hole.width() * 1.4f) {
            val rr = hole.width() / 2
            val cy = hole.height() / 2
            hole.set(hole.centerX() - rr, cy - rr, hole.centerX() + rr, cy + rr)
        }
        sysHole.set(hole)
        if (prefs.anchor == "center") hole.offset(w / 2 - hole.centerX(), 0f)
    }

    // No lens: centred in the status bar
    private fun floating(cut: DisplayCutout?) {
        val top = max(ui.dp(4f), (barTop(cut) - ui.dp(PILL_DP)) / 2)
        hole.set(w / 2 - ui.dp(10f), top + PAD_DP.dp, w / 2 + ui.dp(10f), top + ui.dp(PILL_DP) - PAD_DP.dp)
        sysHole.setEmpty()
    }

    private val Float.dp get() = ui.dp(this)

    private fun barTop(cut: DisplayCutout?): Float {
        val safe = if (Build.VERSION.SDK_INT >= 29) cut?.safeInsetTop ?: 0 else 0
        return if (safe > 0) safe.toFloat() else bar
    }

    // Upside down: values of the other edge
    var tunable = true
        private set

    // Half-dp steps per screen and direction
    private var nudge = 0f
    private fun calibrate(cut: DisplayCutout?) {
        nudge = 0f
        tunable = !(rotation == Surface.ROTATION_180 && !lens && cut != null)
        if (!tunable) return
        val at = suffix(big, landscape)
        val natural = rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180
        val grow = ui.dp(prefs.cal("cal.size", at, natural) / 4f)
        hole.inset(-grow, -grow)
        nudge = ui.dp(prefs.cal("cal.y", at, natural) / 2f)
        hole.offset(ui.dp(prefs.cal("cal.x", at, natural) / 2f), nudge)
    }

    private fun shape(cut: DisplayCutout?) {
        // Settings still apply on devices that already draw their own camera island.
        val widthScale = prefs.pillSize / 100f
        val heightScale = prefs.pillHeight / 100f
        val padX = ui.dp(PAD_DP) * widthScale
        val padY = ui.dp(PAD_DP) * heightScale
        val cameraHeight = hole.height() + padY * 2
        // Never shrink through the camera; the user setting controls the surrounding pill.
        val tall = max(hole.height(), max(ui.dp(if (shared) SHARED_DP else PILL_DP) * heightScale, cameraHeight))
        val top = if (notchAtEdge) 0f else max(0f, hole.centerY() - tall / 2)
        val bottom = if (notchAtEdge) max(tall, hole.bottom + padY) else top + tall
        pill.set(hole.left - padX, top, hole.right + padX, bottom)
        statusBottom = max(pill.bottom, barTop(cut))
        wingBase = if (shared) max(pill.height() * 1.14f, ui.dp(SHARED_WING_DP)) else max(ui.dp(PILL_DP * 1.3f), ui.dp(36f))
        // Idle pill hugs the camera
        val base = ui.dp(PILL_DP * if (prefs.idleEyes) 3.4f else 2.2f)
        val snug = max(base * widthScale, pill.width())
        val rw = if (shared) max(snug, pill.width() + wingBase * 2 * widthScale) else snug
        val gap = ui.s4
        val restTop = if (notchAtEdge) pill.top - pill.height() / 2 else pill.top
        rest.set(hole.centerX() - rw / 2, restTop, hole.centerX() + rw / 2, pill.bottom)
        if (rest.left < gap) rest.offset(gap - rest.left, 0f)
        if (rest.right > w - gap) rest.offset(w - gap - rest.right, 0f)
    }

    private fun belowStatusBar(cut: DisplayCutout?) {
        // Calibration still lowers it from there
        val shift = max(0f, max(bar, barTop(cut)) + ui.s4 + max(0f, nudge) - pill.top)
        if (shift <= 0f) return
        hole.offset(0f, shift)
        sysHole.offset(0f, shift)
        pill.offset(0f, shift)
        rest.offset(0f, shift)
        statusBottom = pill.bottom
    }

    // Free width between bars, cutouts, and margins
    fun panelLeft() = max(ui.edge, left + ui.s8)
    fun panelRight() = w - max(ui.edge, right + ui.s8)
    fun panelBottom() = h - below - ui.s16

    fun turn() = when (rotation) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }

    companion object {
        const val BIG_DP = 600
        private const val PILL_DP = 30f
        private const val PAD_DP = 5f
        // Just past HyperOS's 35 by 109 dp
        private const val SHARED_DP = 36f
        private const val SHARED_WING_DP = 41f

        fun suffix(big: Boolean, landscape: Boolean) = (if (big) ".b" else "") + (if (landscape) ".l" else "")
    }
}
