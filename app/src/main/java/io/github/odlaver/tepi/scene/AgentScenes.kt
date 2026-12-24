package io.github.odlaver.tepi.scene

import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import io.github.odlaver.tepi.AgentAsk
import io.github.odlaver.tepi.AgentRun
import io.github.odlaver.tepi.AskQuestion
import io.github.odlaver.tepi.AskState
import io.github.odlaver.tepi.Block
import io.github.odlaver.tepi.Confirm
import io.github.odlaver.tepi.Icon
import io.github.odlaver.tepi.Pc
import io.github.odlaver.tepi.R
import io.github.odlaver.tepi.Request
import io.github.odlaver.tepi.SessionsPage

// Permission request from a laptop agent
class AgentScene(host: Host, private val pc: Pc) : Scene(host) {
    override val id = "agent"
    override val priority = 100
    private val taps = Taps()
    private val tmp = RectF()
    private val mono = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val block = Block(4)

    // Texts of the request on screen
    private var ask: AgentAsk? = null
    private var count = 0
    private var title = ""
    private var meta = ""
    private var flags = ""
    // Question page on the card
    private var page = 0

    // The full page already shows this prompt: stay out of its way
    private fun open() = pc.asks.filter { !AskState.showing(it) }

    override fun live() = open().isNotEmpty()
    override fun card() = true

    override fun drawCompact(c: Canvas, left: RectF, right: RectF, a: Float) {}

    private fun load(): AgentAsk? {
        val all = open()
        val it = all.firstOrNull()
        if (it === ask && all.size == count) return it
        val was = ask
        if (it == null || was == null || AskState.keyOf(it) != AskState.keyOf(was)) page = 0
        ask = it
        count = all.size
        if (it == null) return null
        title = when {
            it.question -> host.ctx.getString(R.string.agent_question, it.agent)
            it.isPlan -> host.ctx.getString(R.string.agent_plan, it.agent)
            else -> host.ctx.getString(R.string.agent_asks, it.agent, it.tool)
        } + if (count > 1) "  +${count - 1}" else ""
        meta = listOf(it.project, it.note).filter { s -> s.isNotEmpty() }.joinToString(" · ")
        flags = it.flags.joinToString(" · ")
        return it
    }

    // Follows the current theme and font size
    private fun body(ask: AgentAsk, w: Float): StaticLayout {
        mono.color = ui.bodyInk.color
        mono.textSize = ui.sp(11f)
        val shown = when {
            ask.question -> ask.questions[page.coerceIn(0, ask.questions.size - 1)].question
            ask.isPlan -> ask.plan.ifEmpty { ask.detail }
            else -> ask.key.ifEmpty { ask.detail }
        }
        return block.of(shown, mono, (w - ui.s24).toInt())
    }

    override fun panelHeight(w: Float): Float {
        val it = load() ?: return 0f
        if (host.locked) return ui.dp(36f)
        if (it.question && it.questions.isNotEmpty()) return askHeight(it, w)
        return ui.dp(36f) + ui.s12 + body(it, w).height + ui.s20 + (if (flags.isEmpty()) 0f else ui.dp(16f)) + ui.s12 + ui.btnH
    }

    override fun drawPanel(c: Canvas, r: RectF, a: Float) {
        taps.clear()
        val it = load() ?: return
        tmp.set(r.left, r.top, r.left + ui.dp(36f), r.top + ui.dp(36f))
        ui.fill(c, tmp, ui.dp(18f), ui.fill, a)
        ui.icon(c, Icon.Laptop, tmp.centerX(), tmp.centerY(), ui.dp(18f), ui.ink, a)
        val tx = tmp.right + ui.s12
        if (host.locked) {
            ui.text(c, host.ctx.getString(R.string.agent_locked), ui.title, tx, ui.baseline(ui.title, tmp.centerY()), r.right - tx, a)
            return
        }
        ui.text(c, title, ui.title, tx, r.top + ui.dp(15f), r.right - tx, a)
        ui.text(c, meta, ui.body, tx, r.top + ui.dp(32f), r.right - tx, a)
        if (it.question && it.questions.isNotEmpty()) { drawAsk(c, r, it, a); return }
        var y = r.top + ui.dp(36f) + ui.s12
        val l = body(it, r.width())
        tmp.set(r.left, y, r.right, y + l.height + ui.s20)
        ui.fill(c, tmp, ui.dp(10f), ui.fill, a)
        l.drawAt(c, r.left + ui.s12, y + ui.dp(10f), a)
        y = tmp.bottom
        if (flags.isNotEmpty()) { ui.text(c, flags, ui.small, r.left, y + ui.dp(13f), r.width(), a); y += ui.dp(16f) }
        y += ui.s12
        // Nobody allows what the card cannot show
        val whole = !it.question && !it.isPlan && it.brief && l.getEllipsisCount(l.lineCount - 1) == 0
        // Laptop protocol 3: "similar" between Deny and Allow
        val three = whole && it.similar.isNotEmpty()
        val of = if (three) 3 else 2
        ui.button(c, taps.slot(ui, DENY, r, y, 0, of), host.ctx.getString(R.string.deny), a, false, Icon.Close)
        // Questions and plans: answered on the full page
        if (it.question || it.isPlan) {
            ui.button(c, taps.slot(ui, READ, r, y, 1, 2), host.ctx.getString(if (it.question) R.string.ask_answer else R.string.plan_read), a, true, Icon.Eye)
            return
        }
        if (three) ui.button(c, taps.slot(ui, SIMILAR, r, y, 1, 3), host.ctx.getString(R.string.similar_short), a, false)
        val go = taps.slot(ui, if (whole) ALLOW else READ, r, y, of - 1, of)
        if (whole) ui.button(c, go, host.ctx.getString(R.string.allow), a, true, Icon.Check)
        else ui.button(c, go, host.ctx.getString(R.string.request_read), a, true, Icon.Eye)
    }

    override fun tap(x: Float, y: Float): Boolean {
        val it = load() ?: return false
        if (host.locked) { host.unlock(); return true }
        val id = taps.at(ui, x, y)
        if (id == Taps.NONE) return false
        host.haptic()
        if (it.question && it.questions.isNotEmpty()) {
            val q = it.questions[page.coerceIn(0, it.questions.size - 1)]
            when {
                id >= OPT -> AskState.toggle(q, id - OPT)
                id == OFF -> {}
                id == PREV -> if (page > 0) page--
                id == NEXT -> if (page < it.questions.size - 1) page++
                id == SEND -> AskState.answers(it)?.let { map -> pc.answer(it.id, map); AskState.forget(it) }
                id == DENY -> pc.decide(it.id, "deny")
                // Own words, typed right on the island
                id == OTHER -> host.input(host.ctx.getString(R.string.ask_other), AskState.other(q)) { t ->
                    AskState.setOther(q, t)
                    if (!q.multi && t.isNotBlank()) AskState.picked(q).clear()
                    host.refresh()
                }
                else -> host.open(Intent(host.ctx, Request::class.java).putExtra(Confirm.ID, it.id))
            }
            host.refresh()
            return true
        }
        when (id) {
            DENY -> pc.decide(it.id, "deny")
            READ -> host.open(Intent(host.ctx, Request::class.java).putExtra(Confirm.ID, it.id))
            SIMILAR -> host.open(Intent(host.ctx, Confirm::class.java).putExtra(Confirm.ID, it.id).putExtra(Confirm.WHAT, host.ctx.getString(R.string.similar_what, it.similar))
                .putExtra(Confirm.SIMILAR, true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
            else -> host.open(Intent(host.ctx, Confirm::class.java).putExtra(Confirm.ID, it.id).putExtra(Confirm.WHAT, it.key).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        return true
    }

    // Swipe up: answer at the terminal instead
    override fun dismiss() {}

    override fun describe(): String {
        val it = load() ?: return ""
        return if (host.locked) host.ctx.getString(R.string.agent_locked) else "$title. ${it.key}"
    }

    // Question card: options picked right on the island, like the laptop
    private fun row(q: AskQuestion) = ui.dp(if (q.options.any { o -> o.description.isNotEmpty() }) 46f else 38f)
    private fun otherRow() = ui.dp(34f)

    private fun askHeight(it: AgentAsk, w: Float): Float {
        val q = it.questions[page.coerceIn(0, it.questions.size - 1)]
        val h = ui.dp(36f) + ui.s12 + ui.dp(16f) + body(it, w).height + ui.s8 + q.options.size * row(q) + otherRow() + ui.s12 + ui.btnH
        // Long lists still fit the screen; the full page has the rest
        return minOf(h, host.room)
    }

    private fun drawAsk(c: Canvas, r: RectF, it: AgentAsk, a: Float) {
        val n = it.questions.size
        page = page.coerceIn(0, n - 1)
        val q = it.questions[page]
        val chosen = AskState.picked(q)
        var y = r.top + ui.dp(36f) + ui.s12
        val hint = host.ctx.getString(if (q.multi) R.string.ask_pick_any else R.string.ask_pick_one)
        val head = listOf(q.header, hint).filter { s -> s.isNotEmpty() }.joinToString(" · ") + if (n > 1) "   ${page + 1}/$n" else ""
        ui.text(c, head, ui.small, r.left, y + ui.dp(11f), r.width(), a)
        y += ui.dp(16f)
        val l = body(it, r.width())
        l.drawAt(c, r.left, y, a)
        y += l.height + ui.s8
        val rh = row(q)
        // Keep the buttons on screen when the list is long
        val floor = r.bottom - ui.btnH - ui.s12 - otherRow()
        for ((oi, op) in q.options.withIndex()) {
            if (y + rh > floor + ui.s4) break
            val box = taps.add(OPT + oi, r.left, y, r.right, y + rh - ui.s4)
            val on = oi in chosen
            ui.fill(c, box, ui.dp(10f), if (on) ui.fillStrong else ui.fill, a)
            val cx = box.left + ui.dp(18f)
            val cy = box.centerY()
            val round = if (q.multi) ui.dp(4f) else ui.dp(8f)
            if (on) {
                tmp.set(cx - ui.dp(8f), cy - ui.dp(8f), cx + ui.dp(8f), cy + ui.dp(8f))
                ui.fill(c, tmp, round, ui.ink, a)
                ui.icon(c, Icon.Check, cx, cy, ui.dp(12f), ui.surface, a)
            } else {
                ui.stroke.color = ui.alpha(ui.faint, a)
                ui.stroke.strokeWidth = ui.dp(1.5f)
                tmp.set(cx - ui.dp(7.5f), cy - ui.dp(7.5f), cx + ui.dp(7.5f), cy + ui.dp(7.5f))
                c.drawRoundRect(tmp, round, round, ui.stroke)
            }
            val tx = cx + ui.dp(18f)
            val tw = box.right - tx - ui.s8
            if (op.description.isEmpty()) ui.text(c, op.label, ui.label, tx, ui.baseline(ui.label, cy), tw, a)
            else {
                ui.text(c, op.label, ui.label, tx, cy - ui.dp(2f), tw, a)
                ui.text(c, op.description, ui.small, tx, cy + ui.dp(12f), tw, a)
            }
            y += rh
        }
        // "Other": typed on the island
        val typed = AskState.other(q).replace('\n', ' ').trim()
        val ob = taps.add(OTHER, r.left, y, r.right, y + otherRow() - ui.s4)
        ui.icon(c, Icon.Note, ob.left + ui.dp(18f), ob.centerY(), ui.dp(14f), ui.faint, a)
        ui.text(c, if (typed.isEmpty()) host.ctx.getString(R.string.ask_other) + "…" else "\u201C$typed\u201D", ui.body, ob.left + ui.dp(36f), ui.baseline(ui.body, ob.centerY()), ob.width() - ui.dp(42f), a)
        y = r.bottom - ui.btnH
        // Deny, back, then next or send
        val of = if (n > 1) 3 else 2
        ui.button(c, taps.slot(ui, DENY, r, y, 0, of), host.ctx.getString(R.string.deny), a, false, Icon.Close)
        if (n > 1) ui.button(c, taps.slot(ui, if (page > 0) PREV else OFF, r, y, 1, of), "\u2039  ${page + 1}/$n", if (page > 0) a else a * 0.4f, false)
        if (page < n - 1) {
            val ok = AskState.value(q) != null
            ui.button(c, taps.slot(ui, NEXT, r, y, of - 1, of), "\u203A", if (ok) a else a * 0.4f, ok)
        } else {
            val ready = AskState.ready(it)
            ui.button(c, taps.slot(ui, if (ready) SEND else OFF, r, y, of - 1, of), host.ctx.getString(R.string.ask_send), if (ready) a else a * 0.4f, true, Icon.Check)
        }
    }

    private companion object {
        const val DENY = 0
        const val ALLOW = 1
        const val READ = 2
        const val PREV = 3
        const val NEXT = 4
        const val SEND = 5
        const val OTHER = 6
        const val OFF = 7
        const val SIMILAR = 8
        const val OPT = 100
    }
}

// Agent sessions on Home
class AgentRow(private val host: Host, private val pc: Pc) : HomeRow {
    private var from: List<AgentRun>? = null
    private var online = false
    private var label = ""
    private var value = ""

    override val spare get() = 1
    override fun personal() = true

    // Only a paired laptop reports sessions
    override fun visible() = pc.runs.isNotEmpty()
    override fun height(w: Float) = host.ui.dp(PAIR)
    override fun draw(c: Canvas, r: RectF, a: Float) {
        val ui = host.ui
        val runs = pc.runs
        if (runs.isEmpty()) return
        if (runs !== from || pc.online != online) {
            from = runs
            online = pc.online
            val busy = runs.firstOrNull { it.state == "working" || it.state == "waiting" } ?: runs.first()
            label = host.ctx.getString(R.string.agents_n, runs.size) + if (online) "" else " · " + host.ctx.getString(R.string.offline)
            value = if (busy.activity.isEmpty()) busy.project else "${busy.project} · ${busy.activity}"
        }
        ui.text(c, label, ui.body, r.left, r.top + ui.dp(12f), r.width(), a)
        ui.text(c, value, ui.label, r.left, r.top + ui.dp(30f), r.width(), a)
    }

    // Sessions page: details and "Send command" (laptop protocol 4)
    override fun tap(x: Float, y: Float): Boolean {
        host.haptic()
        host.open(Intent(host.ctx, SessionsPage::class.java))
        return true
    }
}
