package io.github.odlaver.tepi

// Agent sessions on the laptop; a row opens the session as a chat (SessionChat), where Claude Code
// sessions take a command (laptop protocol 4) and show their conversation (protocol 5).
class SessionsPage : Page() {
    private var open = false
    // What the page shows; a new list from the laptop rebuilds it
    private var shown: List<AgentRun>? = null
    private var shownOn = false
    private var shownOnline = false

    // Nothing to type here, so a new list always redraws (the old page held back while a box had text)
    private val poll = object : Runnable {
        override fun run() {
            val pc = Listener.instance?.pc
            if (open && pc != null && (pc.runs !== shown || pc.queueOn != shownOn || pc.online != shownOnline)) rebuild()
            if (open) col.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        super.onResume()
        open = true
        col.removeCallbacks(poll)
        rebuild()
        poll.run()
    }

    override fun onPause() {
        open = false
        col.removeCallbacks(poll)
        super.onPause()
    }

    override fun build() {
        header(getString(R.string.sessions_title))
        val pc = Listener.instance?.pc
        shown = pc?.runs
        shownOn = pc?.queueOn == true
        shownOnline = pc?.online == true
        if (pc == null || !pc.paired) { note(getString(R.string.sessions_unpaired)); return }
        val runs = pc.runs
        if (!pc.online) note(getString(R.string.sessions_offline))
        if (runs.isEmpty()) { note(getString(R.string.agents_idle)); return }
        when {
            // Laptop before protocol 4: no handles, nothing to open
            runs.none { it.handle > 0 } -> note(getString(R.string.cmd_old_laptop))
            !pc.queueOn && runs.any { it.commands } -> note(getString(R.string.cmd_off))
        }
        val g = group()
        for (r in runs) session(r, g)
    }

    private fun stateWord(s: String) = getString(when (s) {
        "working" -> R.string.st_working
        "waiting" -> R.string.st_waiting
        "done" -> R.string.st_done
        // Restored after a laptop restart
        "idle" -> R.string.st_idle
        else -> R.string.st_ready
    })

    private fun session(r: AgentRun, g: android.widget.LinearLayout) {
        val title = listOf(r.project.ifEmpty { getString(R.string.laptop) }, stateWord(r.state)).joinToString(" \u00b7 ")
        val waiting = r.waiting.size
        val detail = listOf(r.agent, r.activity, if (waiting > 0) getString(R.string.cmd_queued_n, waiting) else "").filter { it.isNotEmpty() }.joinToString(" \u00b7 ")
        // Protocol 4 and up: the row opens the chat
        val tap: (() -> Unit)? = if (r.handle > 0) { { startActivity(SessionChat.of(this, r.handle)) } } else null
        row(g, title, detail.ifEmpty { null }, icon = Icon.Chat, key = "run.${r.handle}.${r.project}", onClick = tap)
    }
}
