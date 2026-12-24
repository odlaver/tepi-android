package io.github.odlaver.tepi

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// One agent session as a chat (laptop protocol 5). The conversation comes from the laptop on request
// (its Claude Code transcript, read there), polled every 2 s while this page is open. Commands typed here
// still pass the fingerprint or screen lock, then show as right bubbles: waiting, then sent.
@Suppress("DEPRECATION")
class SessionChat : Page() {
    private var handle = 0
    private lateinit var named: TextView
    private lateinit var byline: TextView
    private lateinit var strip: TextView
    private lateinit var hint: TextView
    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout
    private lateinit var box: EditText
    private lateinit var send: ImageView

    // Conversation so far, oldest first; seq of the newest
    private val lines = ArrayList<ChatLine>()
    private var after = -1L
    private var more = false
    private var off = false
    private var asking = false
    private var live = false
    private var first = true
    // Passed the device check, not yet in the laptop's list
    private var sending: String? = null
    private var sendingAt = 0L
    // What the list shows; same signature, nothing redrawn
    private var drawn = ""
    private var shownRuns: List<AgentRun>? = null
    private var shownOnline = false

    private val pc get() = Listener.instance?.pc
    private fun session(): AgentRun? = pc?.runs?.firstOrNull { it.handle == handle }

    // Status, countdown and queue changes; once a second
    private val tick = object : Runnable {
        override fun run() {
            if (!live) return
            val p = pc
            if (p != null && (p.runs !== shownRuns || p.online != shownOnline)) draw() else status()
            list.postDelayed(this, 1000)
        }
    }

    // New conversation lines, incrementally
    private val poll = object : Runnable {
        override fun run() {
            if (!live) return
            ask()
            list.postDelayed(this, POLL)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        handle = intent.getIntExtra(HANDLE, 0)
        super.onCreate(savedInstanceState)
        setContentView(layout())
        if (handle <= 0) finish()
    }

    // The page is drawn by layout(), not by the settings rows
    override fun build() {}

    private fun layout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(paper)
        }
        // Bars, cutout and keyboard: the input stays right above the keyboard
        root.setOnApplyWindowInsetsListener { v, insets ->
            val end = atEnd()
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            if (end) toEnd()
            insets
        }

        // Header: back, project, agent
        val head = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(6f), dpi(4f) + brow, dpi(16f), dpi(4f))
        }
        head.addView(tool(Icon.Up, getString(R.string.back)) { finish() }.apply { rotation = -90f }, LinearLayout.LayoutParams(dpi(48f), dpi(48f)))
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(4f), 0, 0, 0) }
        named = heading(text("", 19f, ink, bold = true)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        byline = text("", 13f, sub).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        names.addView(named)
        names.addView(byline)
        head.addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(head, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Slim status strip
        val band = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(fill)
            setPadding(dpi(16f), dpi(7f), dpi(16f), dpi(7f))
        }
        strip = text("", 13f, ink).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END; fontFeatureSettings = "tnum" }
        hint = small("").apply { visibility = View.GONE; setPadding(0, dpi(2f), 0, 0) }
        band.addView(strip)
        band.addView(hint)
        root.addView(band, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Bubbles, newest at the bottom
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(12f), dpi(8f), dpi(12f), dpi(12f))
        }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(list, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        // Input bar: grows to four lines, send at the right
        val bar = LinearLayout(this).apply {
            gravity = Gravity.BOTTOM
            setPadding(dpi(10f), dpi(6f), dpi(10f), dpi(8f))
        }
        box = EditText(this).apply {
            // Same id after rotation keeps the text
            id = getString(R.string.chat_hint).hashCode() and 0xFFFFFF or 1
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(false)
            setHorizontallyScrolling(false)
            minLines = 1
            maxLines = 4
            isVerticalScrollBarEnabled = true
            filters = arrayOf<InputFilter>(InputFilter.LengthFilter(Pc.REPLY_MAX))
            this.hint = getString(R.string.chat_hint)
            textSize = 16f
            setTextColor(ink)
            setHintTextColor(sub)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            minHeight = dpi(44f)
            background = GradientDrawable().apply { setColor(fill); cornerRadius = dp(22f) }
            setPadding(dpi(16f), dpi(10f), dpi(16f), dpi(10f))
        }
        send = ImageView(this).apply {
            setImageDrawable(IconDrawable(Icon.Send, paper, dpi(20f)))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = getString(R.string.chat_send)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ink) }
            press(22f, ink) { go() }
        }
        bar.addView(box, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bar.addView(send, LinearLayout.LayoutParams(dpi(44f), dpi(44f)).apply { marginStart = dpi(8f) })
        root.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return root
    }

    override fun onResume() {
        super.onResume()
        // Back from the device check: the sent text leaves the box and waits as a bubble
        pc?.let { p ->
            p.sentCommand?.let { (h, t) ->
                if (h == handle) {
                    if (box.text?.toString()?.trim() == t.trim()) box.setText("")
                    sending = t.trim()
                    sendingAt = System.currentTimeMillis()
                    p.sentCommand = null
                    first = true
                }
            }
        }
        live = true
        list.removeCallbacks(tick)
        list.removeCallbacks(poll)
        draw()
        tick.run()
        poll.run()
    }

    override fun onPause() {
        live = false
        list.removeCallbacks(tick)
        list.removeCallbacks(poll)
        super.onPause()
    }

    // One request at a time; older laptops are never asked
    private fun ask() {
        val p = pc ?: return
        if (asking || !p.chats || !p.online || handle <= 0) return
        asking = true
        p.chat(handle, after) { b ->
            asking = false
            if (b == null || isDestroyed) return@chat
            if (b.reset) { lines.clear(); after = -1L; more = false }
            off = b.off
            if (b.off) {
                lines.clear()
                after = -1L
            } else {
                val fresh = after < 0
                for (l in b.items) if (l.seq > after) { lines.add(l); after = l.seq }
                if (fresh && b.items.isNotEmpty()) first = true
                while (lines.size > KEEP) { lines.removeAt(0); more = true }
                if (fresh && b.items.size >= MORE_AT) more = true
            }
            draw()
        }
    }

    private fun draw() {
        val p = pc
        shownRuns = p?.runs
        shownOnline = p?.online == true
        val r = session()
        val queue = r?.queue.orEmpty()
        // Sent ones already in the conversation show there
        val said = lines.filter { it.role == "phone" }.map { it.text.trim() }.toHashSet()
        val shown = queue.filterNot { it.sent && it.text.trim() in said }
        sending?.let { t ->
            if (queue.any { it.text.trim() == t } || t in said || System.currentTimeMillis() - sendingAt > SENDING_MS) sending = null
        }
        status()
        val sig = StringBuilder().append(after).append('|').append(off).append('|').append(p?.chats).append('|').append(p?.chatOn).append('|')
            .append(r?.commands).append('|').append(more).append('|').append(sending).append('|').append(r == null)
        for (q in shown) sig.append(q.id).append(q.state).append(',')
        if (sig.toString() == drawn) return
        drawn = sig.toString()
        val end = atEnd()
        list.removeAllViews()
        when {
            r == null -> {}
            p?.chats != true -> tell(getString(R.string.chat_old_laptop))
            off || p?.chatOn != true -> tell(getString(R.string.chat_off))
            !r.commands && lines.isEmpty() -> tell(getString(R.string.chat_other_agent))
            more -> tell(getString(R.string.chat_more))
        }
        if (lines.isEmpty() && shown.isEmpty() && sending == null && r != null && p?.chatOn == true && !off && r.commands) tell(getString(R.string.chat_empty))
        var prev = ""
        for (l in lines) {
            when (l.role) {
                "tool" -> chip(l.text, prev != "tool" && prev.isNotEmpty())
                "assistant" -> bubble(l.text, false, card, ink, null, null, prev != "assistant" && prev.isNotEmpty())
                "phone" -> bubble(l.text, true, ink, paper, getString(R.string.chat_from_phone), null, prev != "phone" && prev != "user" && prev.isNotEmpty())
                else -> bubble(l.text, true, ink, paper, null, null, prev != "user" && prev != "phone" && prev.isNotEmpty())
            }
            prev = l.role
        }
        for (q in shown) {
            val gap = prev.isNotEmpty() && prev != "user" && prev != "phone"
            if (q.sent) bubble(q.text, true, ink, paper, getString(R.string.chat_sent), null, gap)
            // Waiting: grey, with its time and a cancel; cancel needs no check, it only stops something
            else bubble(q.text, true, fill, ink, getString(R.string.chat_pending_at, Words.time(q.at, this)), q.id, gap)
            prev = "phone"
        }
        sending?.let { bubble(it, true, fill, ink, getString(R.string.chat_sending), null, prev.isNotEmpty() && prev != "user" && prev != "phone") }
        if (end || first) toEnd()
        first = false
    }

    // Strip under the header, the hint below it, and whether the box takes a command
    private fun status() {
        val p = pc
        val r = session()
        val now = System.currentTimeMillis()
        named.text = r?.project?.ifEmpty { null } ?: getString(R.string.laptop)
        if (named.text.toString() != (getTitle()?.toString() ?: "")) setTitle(named.text)
        byline.text = listOfNotNull(r?.agent?.ifEmpty { null }, p?.name?.ifEmpty { null }).joinToString(" \u00b7 ")
        var extra: String? = null
        strip.text = when {
            p == null || !p.paired -> getString(R.string.sessions_unpaired)
            !p.online -> getString(R.string.chat_offline)
            r == null -> getString(R.string.chat_gone)
            r.wait == "held" -> {
                extra = getString(R.string.chat_held_note)
                getString(R.string.chat_held, clock(r.waitUntil - now))
            }
            r.wait == "idle" -> {
                if (!p.replyOn && r.commands) extra = getString(R.string.chat_idle_hint)
                getString(R.string.chat_idle)
            }
            r.state == "working" -> if (r.activity.isEmpty()) getString(R.string.chat_working_plain) else getString(R.string.chat_working, r.activity)
            r.state == "waiting" -> getString(R.string.chat_permission, r.activity)
            // Older laptops: state word and activity
            else -> listOf(stateWord(r.state), r.activity).filter { it.isNotEmpty() }.joinToString(" \u00b7 ")
        }
        hint.say(extra)
        // The box: only for a Claude Code session that takes commands now
        val why = when {
            p == null || r == null -> ""
            r.handle <= 0 -> getString(R.string.cmd_old_laptop)
            !r.commands -> getString(R.string.chat_no_commands)
            !p.queueOn -> getString(R.string.cmd_off)
            r.waiting.size >= MAX -> getString(R.string.cmd_full, MAX)
            else -> null
        }
        val can = why == null
        if (box.isEnabled != can) box.isEnabled = can
        send.isEnabled = can
        send.alpha = if (can) 1f else 0.35f
        val h = why ?: getString(R.string.chat_hint)
        if (box.hint?.toString() != h) box.hint = h
    }

    private fun stateWord(s: String) = getString(when (s) {
        "working" -> R.string.st_working
        "waiting" -> R.string.st_waiting
        "done" -> R.string.st_done
        "idle" -> R.string.st_idle
        else -> R.string.st_ready
    })

    // m:ss, never below zero
    private fun clock(ms: Long): String {
        val s = (maxOf(0L, ms) + 999L) / 1000L
        return "%d:%02d".format(s / 60L, s % 60L)
    }

    private fun go() {
        val r = session() ?: return
        val t = box.text?.toString()?.trim().orEmpty()
        if (t.isEmpty()) { toast(getString(R.string.cmd_empty)); return }
        // Makes the agent act: fingerprint or screen lock first
        startActivity(Intent(this, Confirm::class.java).putExtra(Confirm.ID, r.handle).putExtra(Confirm.COMMAND, t).putExtra(Confirm.WHAT, t))
    }

    private fun tell(s: String) {
        list.addView(small(s).apply { gravity = Gravity.CENTER; setPadding(dpi(16f), dpi(10f), dpi(16f), dpi(10f)) },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private val most get() = (minOf(resources.displayMetrics.widthPixels, dpi(MAX_W)) * 0.8f).toInt()

    // Right for the person, left for the agent; the tail corner is small
    private fun bubble(s: String, mine: Boolean, tone: Int, color: Int, caption: String?, cancel: Int?, gap: Boolean) {
        val big = dp(18f)
        val tail = dp(5f)
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(tone)
                cornerRadii = if (mine) floatArrayOf(big, big, big, big, tail, tail, big, big) else floatArrayOf(big, big, big, big, big, big, tail, tail)
            }
            setPadding(dpi(13f), dpi(8f), dpi(13f), dpi(8f))
        }
        inner.addView(text(s, 15f, color).apply {
            setLineSpacing(0f, 1.12f)
            maxWidth = most - dpi(26f)
            setTextIsSelectable(true)
        })
        if (caption != null || cancel != null) {
            val foot = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            if (caption != null) foot.addView(text(caption, 12f, withAlpha(color, 170)))
            if (cancel != null) foot.addView(ImageView(this).apply {
                setImageDrawable(IconDrawable(Icon.Close, color, dpi(14f)))
                scaleType = ImageView.ScaleType.CENTER
                contentDescription = getString(R.string.chat_cancel)
                press(14f, color) {
                    pc?.cancelCommand(cancel)
                    this@SessionChat.draw()
                }
            }, LinearLayout.LayoutParams(dpi(32f), dpi(28f)).apply { marginStart = dpi(4f) })
            inner.addView(foot, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END; topMargin = dpi(2f) })
        }
        val row = LinearLayout(this).apply {
            gravity = if (mine) Gravity.END else Gravity.START
            addView(inner, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        list.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpi(if (gap) 12f else 3f) })
    }

    // Tool use: one small grey line
    private fun chip(s: String, gap: Boolean) {
        val chip = text(s, 12.5f, sub).apply {
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = most
            background = GradientDrawable().apply { setColor(fill); cornerRadius = dp(10f) }
            setPadding(dpi(10f), dpi(4f), dpi(10f), dpi(4f))
            setCompoundDrawablesRelative(IconDrawable(Icon.Code, sub, dpi(12f)).apply { setBounds(0, 0, dpi(12f), dpi(12f)) }, null, null, null)
            compoundDrawablePadding = dpi(6f)
        }
        val row = LinearLayout(this).apply { gravity = Gravity.START; addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)) }
        list.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpi(if (gap) 12f else 3f) })
    }

    // Near the bottom: new lines keep it there
    private fun atEnd(): Boolean {
        if (!::scroll.isInitialized) return true
        val child = scroll.getChildAt(0) ?: return true
        return child.height - (scroll.scrollY + scroll.height) < dpi(72f)
    }

    private fun toEnd() {
        if (!::scroll.isInitialized) return
        scroll.post { scroll.scrollTo(0, list.height) }
    }

    companion object {
        const val HANDLE = "handle"
        private const val POLL = 2000L
        // Lines kept on the page
        private const val KEEP = 300
        // A first answer this long: older ones exist on the laptop
        private const val MORE_AT = 40
        private const val SENDING_MS = 15_000L
        // Same as the laptop: five waiting per session
        private const val MAX = 5
        private const val MAX_W = 600f

        fun of(c: Context, handle: Int): Intent = Intent(c, SessionChat::class.java).putExtra(HANDLE, handle)
    }
}
