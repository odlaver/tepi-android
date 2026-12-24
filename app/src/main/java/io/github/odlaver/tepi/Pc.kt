package io.github.odlaver.tepi

import android.annotation.TargetApi
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

// brief: key is whole; cut: detail isn't
// kind: permission, question (AskUserQuestion), plan (ExitPlanMode); laptop protocol 2+
// similar: what "allow similar for 10 minutes" covers; empty when not offered (protocol 3)
class AgentAsk(val id: Int, val agent: String, val project: String, val tool: String, val key: String, val note: String, val detail: String, val flags: List<String>, val brief: Boolean, val cut: Boolean,
    val kind: String = "permission", val questions: List<AskQuestion> = emptyList(), val plan: String = "", val planCut: Boolean = false, val similar: String = "") {
    val question get() = kind == "question" && questions.isNotEmpty()
    val isPlan get() = kind == "plan"
}
class AskOption(val label: String, val description: String)
class AskQuestion(val question: String, val header: String, val multi: Boolean, val options: List<AskOption>)
// similar: live "allow similar" rules, label to end time (ms)
// Protocol 4: handle (sessions[].id, 0 = older laptop), agent tag, commands (takes phone commands), queue oldest first
// Protocol 5: wait "held" (a Stop waits for the phone until waitUntil, ms), "idle" (nothing holds it), "" while working
class AgentRun(val project: String, val state: String, val activity: String, val similar: List<Pair<String, Long>> = emptyList(),
    val handle: Int = 0, val agent: String = "", val commands: Boolean = false, val queue: List<QueuedCommand> = emptyList(),
    val wait: String = "", val waitUntil: Long = 0L) {
    fun withQueue(q: List<QueuedCommand>) = AgentRun(project, state, activity, similar, handle, agent, commands, q, wait, waitUntil)
    // Waiting commands only; sent ones stay listed a while (protocol 5)
    val waiting get() = queue.filterNot { it.sent }
}
// A command for the session's next Stop; at in ms. Protocol 5: state "queued" or "sent" (sentAt, ms)
class QueuedCommand(val id: Int, val text: String, val at: Long, val state: String = "queued", val sentAt: Long = 0L) {
    val sent get() = state == "sent"
}
// One line of a session's conversation (protocol 5): role user, assistant, tool or phone; seq rises
class ChatLine(val seq: Long, val role: String, val text: String, val at: Long)
// Reply to a chat request; off: turned off on the laptop; reset: the transcript changed, start over
class ChatBatch(val items: List<ChatLine>, val off: Boolean, val reset: Boolean)
// Finished turn; hold: the agent waits for a reply until `until` (ms), protocol 3
class AgentDone(val id: Int, val agent: String, val project: String, val summary: String, val secs: Int, val failed: Boolean, val at: Long, val hold: Boolean, val until: Long) {
    val waiting get() = hold && until > System.currentTimeMillis()
}
// Pairing QR: LAN addresses, relay base, or both
class PairLink(val hosts: List<String>, val relay: String, val code: String)

// Tepi on the laptop, over Wi-Fi or through the relay
class Pc(private val context: Context, private val vault: Vault, private val prefs: Prefs, private val changed: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val rng = SecureRandom()
    // Guards the poll thread and its state
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val gate = Object()
    @Volatile private var on = false
    @Volatile private var epoch = 0
    private var thread: Thread? = null
    private var poll: HttpURLConnection? = null
    private var lit = false
    // One sender: pushes keep their order
    private val out = Executors.newSingleThreadExecutor()
    private val files = Executors.newSingleThreadExecutor()
    private val sending = Executors.newSingleThreadExecutor()
    private val iconsSent = HashSet<String>()
    // Offers by id|name|size; taken guards both
    private val taken = HashSet<String>()
    private val tries = HashMap<String, Int>()
    @Volatile private var lastLevel = -1
    @Volatile private var lastCharging = false

    @Volatile var asks: List<AgentAsk> = emptyList()
        private set
    @Volatile var runs: List<AgentRun> = emptyList()
        private set
    // Finished turns, newest first
    @Volatile var done: List<AgentDone> = emptyList()
        private set
    @Volatile var online = false
        private set
    // Protocol 4: the laptop takes commands for its sessions (setting "Antrean perintah dari HP")
    @Volatile var queueOn = false
        private set
    // Protocol 5: the laptop answers chat requests (false: older laptop, the chat stays hidden)
    @Volatile var chats = false
        private set
    // Protocol 5: setting "Tampilkan percakapan di HP" on the laptop
    @Volatile var chatOn = false
        private set
    // Protocol 5: a finished Stop can wait for a phone reply (setting "Tunggu balasan dari HP")
    @Volatile var replyOn = false
        private set
    // Last command passed the device check: session handle, text; the sessions page clears its box
    @Volatile var sentCommand: Pair<Int, String>? = null

    // New finished turns, on main
    var onDone: ((List<AgentDone>) -> Unit)? = null

    // Laptop clipboard asked for on the laptop; on main
    var onClip: ((String) -> Unit)? = null

    // Files under way, both directions
    val moves = Transfers { changed() }

    // Laptop file in; null when failed
    var onFile: ((Move, Uri?) -> Unit)? = null

    // File sent; null when failed
    var onSent: ((Move, Parcel?) -> Unit)? = null

    // LAN ip:port, may be empty
    val host get() = prefs.str("pc.host", "")
    // https relay base, may be empty
    val relay get() = prefs.str("pc.relay", "")
    // For display: LAN address, else the relay's domain
    val where get() = host.ifEmpty { relayHost }
    val relayHost get() = relayName(relay)
    val name get() = prefs.str("pc.name", "")
    val paired get() = vault.has("pc.key") && (host.isNotEmpty() || relay.isNotEmpty())
    // Last answer came through the relay
    @Volatile var relayed = false
        private set
    // While on the relay: next time to try Wi-Fi again
    @Volatile private var lanAt = 0L
    private var watch: ConnectivityManager.NetworkCallback? = null
    // Off with the master switch
    val linked get() = on && paired
    var sendNotifs: Boolean
        get() = prefs.bool("pc.notifs", true)
        set(v) = prefs.set("pc.notifs", v)
    var sendOtp: Boolean
        get() = prefs.bool("pc.otp", true)
        set(v) = prefs.set("pc.otp", v)
    // Card and notification when an agent finishes
    var showDone: Boolean
        get() = prefs.bool("pc.done", true)
        set(v) = prefs.set("pc.done", v)
    // Send-copy button on the island's Home
    var clipChip: Boolean
        get() = prefs.bool("pc.clip.chip", true)
        set(v) = prefs.set("pc.clip.chip", v)

    private fun key() = vault.get("pc.key")?.let { Base64.decode(it, Base64.NO_WRAP) }

    // Same derivation as the laptop
    private fun derive(code: String): ByteArray {
        val spec = PBEKeySpec(code.replace("-", "").uppercase().toCharArray(), "tepi.phone.v1".toByteArray(), 60000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun sub(k: ByteArray, label: String): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(k, "HmacSHA256"))
        return m.doFinal(label.toByteArray())
    }

    private fun mac(k: ByteArray, text: String): String {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(sub(k, "mac"), "HmacSHA256"))
        return m.doFinal(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun seal(k: ByteArray, plain: String): String {
        val iv = ByteArray(16).also { rng.nextBytes(it) }
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(sub(k, "enc"), "AES"), IvParameterSpec(iv))
        return Base64.encodeToString(iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    private fun open(k: ByteArray, text: String): String {
        val all = Base64.decode(text, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(sub(k, "enc"), "AES"), IvParameterSpec(all, 0, 16))
        return String(c.doFinal(all, 16, all.size - 16))
    }

    // Signed, sealed POST to base + path; null on any failure (relay 502/503 too).
    // The MAC covers the /phone/... path only, never the relay prefix.
    // quick: LAN try with a relay behind it, give up fast
    private fun call(k: ByteArray, base: String, path: String, body: JSONObject, timeout: Int = 8000, gen: Int = 0, quick: Boolean = false): JSONObject? {
        return try {
            val text = seal(k, body.toString())
            val time = System.currentTimeMillis().toString()
            val nonce = ByteArray(16).also { rng.nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val far = base.startsWith("https://")
            val c = URL(base + path).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = if (far) 10_000 else if (quick) 1500 else 5000
            // Relay adds a hop; still well under Cloudflare's 100 s
            c.readTimeout = if (far) timeout + 10_000 else timeout
            c.doOutput = true
            c.setRequestProperty("X-Tepi-Time", time)
            c.setRequestProperty("X-Tepi-Nonce", nonce)
            c.setRequestProperty("X-Tepi-Mac", mac(k, "POST\n$path\n$time\n$nonce\n$text"))
            // Long poll only: stop() cuts it
            if (gen > 0) synchronized(gate) { if (gen != epoch) return null; poll = c }
            c.outputStream.use { it.write(text.toByteArray()) }
            try {
                // Stopped while connecting: nothing was cut
                if (gen > 0 && gen != epoch) return null
                if (c.responseCode != 200) return null
                val reply = c.inputStream.use { it.readBytes().toString(Charsets.US_ASCII) }
                val got = c.getHeaderField("X-Tepi-Mac") ?: return null
                if (!MessageDigest.isEqual(got.toByteArray(), mac(k, "reply\n$nonce\n$reply").toByteArray())) return null
                JSONObject(open(k, reply))
            } finally {
                c.disconnect()
            }
        } catch (_: Exception) { null }
    }

    // Routes in order: LAN first when it may be near, then the relay
    private fun routes(): List<String> {
        val lan = host.takeIf { it.isNotEmpty() }?.let { "http://$it" }
        val rel = relay.takeIf { it.isNotEmpty() }
        if (lan == null || rel == null) return listOfNotNull(lan, rel)
        if (!nearby()) return listOf(rel)
        // On the relay: Wi-Fi again now and then
        return if (!relayed || System.currentTimeMillis() >= lanAt) listOf(lan, rel) else listOf(rel)
    }

    // Any route that answers; remembers which one did
    private fun reach(k: ByteArray, path: String, body: JSONObject, timeout: Int = 8000, gen: Int = 0): JSONObject? {
        val both = host.isNotEmpty() && relay.isNotEmpty()
        for (base in routes()) {
            if (gen > 0 && gen != epoch) return null
            val far = base.startsWith("https://")
            val r = call(k, base, path, body, timeout, gen, quick = both && !far)
            if (r != null) { took(far); return r }
            if (!far && both) lanAt = System.currentTimeMillis() + LAN_RETRY
        }
        return null
    }

    private fun took(far: Boolean) {
        if (!far) lanAt = 0L
        if (relayed != far) { relayed = far; main.post { changed() } }
    }

    // Wi-Fi or cable could hold the laptop; unknown counts as yes
    private fun nearby(): Boolean {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return true
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } catch (_: Exception) { true }
    }

    // Network changed: try Wi-Fi at once; a dead LAN poll is cut
    private fun watchNet(want: Boolean) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        try {
            if (!want) { watch?.let { cm.unregisterNetworkCallback(it) }; watch = null; return }
            if (watch != null || host.isEmpty() || relay.isEmpty()) return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { lanAt = 0L; wake() }
                override fun onLost(network: Network) {
                    lanAt = 0L
                    synchronized(gate) {
                        if (on && !relayed) poll?.let { c -> Thread({ c.disconnect() }, "cut").start() }
                        lit = true
                        gate.notifyAll()
                    }
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            watch = cb
        } catch (_: Exception) { }
    }

    private fun pairAt(k: ByteArray, base: String, quick: Boolean): JSONObject? =
        call(k, base, "/phone/pair", JSONObject().put("device", Build.MODEL), quick = quick)?.takeIf { it.optBoolean("ok") }

    // LAN addresses first, then the relay; both kept
    fun pairAny(hosts: List<String>, relayBase: String, code: String): Boolean {
        val lans = hosts.mapNotNull { lanOf(it) }.take(3)
        val rel = if (relayBase.isEmpty()) "" else relayOf(relayBase) ?: return false
        if (lans.isEmpty() && rel.isEmpty()) return false
        val k = derive(code)
        var lan = ""
        var r: JSONObject? = null
        for (h in lans) {
            r = pairAt(k, "http://$h", rel.isNotEmpty())
            if (r != null) { lan = h; break }
        }
        var far = false
        if (r == null && rel.isNotEmpty()) {
            r = pairAt(k, rel, false)
            // LAN address kept unproven; Wi-Fi is tried again later
            if (r != null) { lan = lans.firstOrNull() ?: ""; far = true }
        }
        if (r == null) return false
        vault.put("pc.key", Base64.encodeToString(k, Base64.NO_WRAP))
        prefs.set("pc.host", lan)
        prefs.set("pc.relay", rel)
        prefs.set("pc.name", r.optString("pc"))
        relayed = far
        lanAt = if (far) System.currentTimeMillis() + LAN_RETRY else 0L
        // The master switch starts it later
        if (prefs.enabled) start()
        return true
    }

    // tepi://pair?a=ip:port,ip:port&r=<https relay base>&c=CODE; a= private addresses only
    fun parseLink(raw: String?): PairLink? {
        if (raw == null) return null
        val uri = try { Uri.parse(raw.trim()) } catch (_: Exception) { return null }
        if (uri.scheme != "tepi" || uri.host != "pair") return null
        val code = uri.getQueryParameter("c")?.trim()?.uppercase() ?: return null
        if (!Regex("^[A-Z0-9]{4}-?[A-Z0-9]{4}-?[A-Z0-9]{4}$").matches(code)) return null
        val hosts = (uri.getQueryParameter("a") ?: "").split(',').mapNotNull { lanOf(it) }.take(3)
        val rel = uri.getQueryParameter("r")?.let { relayOf(it) } ?: ""
        return if (hosts.isEmpty() && rel.isEmpty()) null else PairLink(hosts, rel, code)
    }

    // ip:port on a private range, or null
    fun lanOf(raw: String): String? {
        val h = raw.trim()
        val port = h.substringAfter(':', "").toIntOrNull() ?: return null
        return if (isLan(h.substringBefore(':')) && port in 1..65535) h else null
    }

    // https://domain[:port]/.../x/<32 hex>, no credentials, query or fragment; normalized or null
    fun relayOf(raw: String): String? {
        val u = try { java.net.URI(raw.trim().trimEnd('/')) } catch (_: Exception) { return null }
        if (!"https".equals(u.scheme, ignoreCase = true)) return null
        if (u.rawUserInfo != null || u.rawQuery != null || u.rawFragment != null) return null
        val h = u.host?.lowercase() ?: return null
        if (!Regex("^[a-z0-9-]+([.][a-z0-9-]+)+$").matches(h)) return null
        val path = u.rawPath ?: return null
        if (!RELAY_PATH.matches(path)) return null
        val port = when (u.port) { -1 -> ""; in 1..65535 -> ":${u.port}"; else -> return null }
        return "https://$h$port$path"
    }

    private fun relayName(base: String): String =
        if (base.isEmpty()) "" else try { java.net.URI(base).host ?: "" } catch (_: Exception) { "" }

    fun forget() {
        stop()
        vault.put("pc.key", null)
        prefs.set("pc.host", "")
        prefs.set("pc.relay", "")
        relayed = false
        lanAt = 0L
        prefs.set("pc.name", "")
        shareTarget(false)
        synchronized(iconsSent) { iconsSent.clear() }
        synchronized(taken) { taken.clear(); tries.clear() }
        asks = emptyList(); runs = emptyList(); done = emptyList()
        for (m in moves.list) moves.drop(m)
        main.post { changed() }
    }

    // "Send to laptop" only while paired
    private fun shareTarget(on: Boolean) {
        val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        try {
            context.packageManager.setComponentEnabledSetting(ComponentName(context, SendActivity::class.java), state, PackageManager.DONT_KILL_APP)
        } catch (_: Exception) { }
    }

    fun start() {
        if (!paired) return
        synchronized(gate) {
            if (on) return
            on = true
            epoch++
            // A thread still leaving takes over
            if (thread == null) thread = Thread({ serve() }, "pc").apply { isDaemon = true; start() }
        }
        watchNet(true)
        shareTarget(true)
    }

    fun stop() {
        synchronized(gate) {
            on = false
            epoch++
            online = false
            thread?.interrupt()
            // Closing a socket can block
            poll?.let { c -> Thread({ c.disconnect() }, "cut").start() }
            poll = null
        }
        watchNet(false)
        asks = emptyList()
        runs = emptyList()
        done = emptyList()
    }

    // Screen lit: poll now, skip any pause
    fun wake() {
        synchronized(gate) { lit = true; gate.notifyAll() }
    }

    // The one poll thread, across quick restarts
    private fun serve() {
        while (true) {
            val gen = synchronized(gate) {
                if (!on) { thread = null; return }
                // Left over from the last stop
                Thread.interrupted()
                epoch
            }
            try { loop(gen) } catch (_: InterruptedException) { }
        }
    }

    // True on change; old epochs never write
    private fun mark(gen: Int, up: Boolean): Boolean = synchronized(gate) {
        if (gen != epoch || online == up) false else { online = up; true }
    }

    private fun loop(gen: Int) {
        var since = -1
        var fails = 0
        while (gen == epoch) {
            // Nothing can be shown; let Wi-Fi sleep
            synchronized(gate) {
                while (gen == epoch && Power.idle(120_000L)) gate.wait()
                lit = false
            }
            val k = key()
            if (k == null) {
                synchronized(gate) { if (gen == epoch) { on = false; online = false } }
                return
            }
            val r = reach(k, "/phone/events", JSONObject().put("since", since), 32000, gen)
            if (r == null) {
                fails++
                if (mark(gen, false)) main.post { changed() }
                // Laptop gone: its questions go too
                if (fails == 3) {
                    since = -1
                    main.post { if (gen == epoch && asks.isNotEmpty()) { asks = emptyList(); changed() } }
                }
                // Slower retries when saving power
                val pause = when { fails < 3 -> 3000L; Power.low(prefs) || !Power.screenOn -> 60_000L; else -> 15_000L }
                synchronized(gate) { if (gen == epoch && !lit) gate.wait(pause) }
                continue
            }
            if (gen != epoch) return
            // Back in reach: battery again
            if (mark(gen, true) && lastLevel >= 0) send(JSONObject().put("battery", JSONObject().put("level", lastLevel).put("charging", lastCharging)))
            fails = 0
            since = r.optInt("v", since)
            val s = r.optJSONObject("s") ?: JSONObject()
            val a = s.optJSONArray("approvals") ?: JSONArray()
            // Protocol 2: questions and plans with real answers
            val rich = s.optInt("pv", 1) >= 2
            // Protocol 3: allow similar, finished turns, replies
            val newer = s.optInt("pv", 1) >= 3
            // Protocol 4: command queue per session
            val queues = s.optInt("pv", 1) >= 4
            val newQueueOn = queues && s.optBoolean("queueOn", false)
            // Protocol 5: wait state, sent commands, chat on request
            val fifth = s.optInt("pv", 1) >= 5
            val newChatOn = fifth && s.optBoolean("chatOn", true)
            val newReplyOn = fifth && s.optBoolean("replyOn", false)
            val newAsks = (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val fl = o.optJSONArray("flags")
                val long = o.optBoolean("truncated")
                val short = o.optString("key")
                val full = o.optString("detail")
                // Before 2.6.6 laptops sent a summary
                val brief = !long && (o.has("cut") || full.isEmpty() || full == short)
                val kind = if (rich) o.optString("kind", "permission") else "permission"
                val qs = o.optJSONArray("questions")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { q ->
                        val ops = q.optJSONArray("options") ?: JSONArray()
                        AskQuestion(q.optString("question"), q.optString("header"), q.optBoolean("multiSelect"),
                            (0 until ops.length()).mapNotNull { ops.optJSONObject(it) }.map { op -> AskOption(op.optString("label"), op.optString("description")) })
                    }.filter { it.question.isNotEmpty() }
                } ?: emptyList()
                AgentAsk(o.optInt("id"), o.optString("agent"), o.optString("project"), o.optString("tool"), short, o.optString("note"),
                    full, if (fl == null) emptyList() else (0 until fl.length()).map { fl.optString(it) }, brief, o.optBoolean("cut", long),
                    kind, qs, o.optString("plan"), o.optBoolean("planCut"), if (newer) o.optString("similar") else "")
            }
            val ss = s.optJSONArray("sessions") ?: JSONArray()
            val newRuns = (0 until ss.length()).map { i ->
                ss.getJSONObject(i).let {
                    val sim = it.optJSONArray("similar") ?: JSONArray()
                    val q = it.optJSONArray("queue") ?: JSONArray()
                    AgentRun(it.optString("project"), it.optString("state"), it.optString("activity"),
                        (0 until sim.length()).mapNotNull { k -> sim.optJSONObject(k) }.map { x -> x.optString("label") to x.optLong("until") },
                        if (queues) it.optInt("id", 0) else 0, it.optString("agent"), queues && it.optBoolean("commands", false) && it.optInt("id", 0) > 0,
                        if (queues) (0 until q.length()).mapNotNull { k -> q.optJSONObject(k) }
                            .map { x -> QueuedCommand(x.optInt("id"), x.optString("text"), x.optLong("at"), if (fifth) x.optString("state", "queued") else "queued", if (fifth) x.optLong("sentAt") else 0L) }
                            .filter { x -> x.id > 0 } else emptyList(),
                        if (fifth) it.optString("wait") else "", if (fifth) it.optLong("waitUntil") else 0L)
                }
            }
            val fin = s.optJSONArray("finished") ?: JSONArray()
            val newDone = (0 until fin.length()).mapNotNull { fin.optJSONObject(it) }.map {
                AgentDone(it.optInt("id"), it.optString("agent"), it.optString("project"), it.optString("summary"), it.optInt("secs"),
                    it.optBoolean("failed"), it.optLong("at"), it.optBoolean("hold"), it.optLong("until"))
            }
            val clip = r.optJSONObject("c")
            main.post {
                if (gen == epoch) {
                    asks = newAsks; runs = newRuns; done = newDone; queueOn = newQueueOn; chats = fifth; chatOn = newChatOn; replyOn = newReplyOn
                    changed()
                    fresh(newDone)
                    clip?.let { clipIn(it) }
                }
            }
            offers(r.optJSONArray("o") ?: JSONArray())
        }
    }

    // Each finished turn once, even after a restart
    private fun fresh(list: List<AgentDone>) {
        val seen = prefs.sp.getLong(DONE_AT, 0L)
        val unseen = list.filter { it.at > seen }
        if (unseen.isEmpty()) return
        prefs.sp.edit().putLong(DONE_AT, unseen.maxOf { it.at }).apply()
        if (showDone) onDone?.invoke(unseen)
    }

    // Laptop clipboard, once per id
    private fun clipIn(c: JSONObject) {
        val id = c.optString("id")
        val text = c.optString("text")
        if (id.isEmpty() || text.isEmpty() || prefs.str(CLIP_ID, "") == id) return
        prefs.set(CLIP_ID, id)
        onClip?.invoke(text)
    }

    // New offers start once, withdrawn ones go
    private fun offers(list: JSONArray) {
        val all = (0 until list.length()).map { list.getJSONObject(it) }.associateBy { "${it.optInt("id")}|${it.optString("name")}|${it.optLong("size")}" }
        val fresh = synchronized(taken) {
            taken.retainAll(all.keys)
            tries.keys.retainAll(all.keys)
            all.filterKeys { taken.add(it) }
        }
        for (m in moves.list) if (!m.sending && m.key !in all && m.state != Move.State.Failed) moves.drop(m)
        for ((offer, o) in fresh) {
            val id = o.optInt("id")
            val old = moves.of(offer)
            val m = old ?: Move(offer, o.optString("name").ifEmpty { "file" }, o.optLong("size"), false, name)
            m.again = { if (synchronized(taken) { tries.remove(offer); offer in taken }) queue(m, id) else moves.drop(m) }
            if (old == null) moves.add(m)
            queue(m, id)
        }
    }

    private fun queue(m: Move, id: Int) {
        moves.set(m, Move.State.Queued)
        files.execute { pull(m, id) }
    }

    // Up to three tries, one per answer
    private fun failed(m: Move) {
        // Cancelled here: the offer stays taken
        if (m.stop) return
        val last = synchronized(taken) {
            if (m.key !in taken) { moves.drop(m); return }
            val n = (tries[m.key] ?: 0) + 1
            tries[m.key] = n
            if (n < 3) taken.remove(m.key)
            n == 3
        }
        if (last) lost(m, R.string.move_cut) else moves.set(m, Move.State.Paused)
    }

    private fun lost(m: Move, why: Int) {
        moves.set(m, Move.State.Failed, why)
        main.post { onFile?.invoke(m, null) }
    }

    // seen: the whole request was on screen
    // similar: also the same tool and pattern for 10 minutes; old laptops allow once
    fun decide(id: Int, decision: String, seen: Boolean = false, similar: Boolean = false) {
        val body = JSONObject().put("id", id).put("decision", decision)
        if (seen) body.put("seen", "all")
        if (similar && decision == "allow") body.put("similar", true)
        out.execute { key()?.let { reach(it, "/phone/decide", body) } }
        asks = asks.filterNot { it.id == id }
        changed()
    }

    // Protocol 2: answers by question text
    fun answer(id: Int, answers: Map<String, String>) = reply(id, JSONObject().put("answers", JSONObject().apply { for ((q, v) in answers) put(q, v) }))

    // Approve the plan, or keep planning with feedback
    fun plan(id: Int, approve: Boolean, feedback: String = "") = reply(id, JSONObject().put("approve", approve).apply { if (!approve) put("feedback", feedback) })

    // Leave it to the terminal prompt
    fun terminal(id: Int) = reply(id, JSONObject().put("terminal", true))

    private fun reply(id: Int, body: JSONObject) {
        body.put("id", id)
        out.execute { key()?.let { reach(it, "/phone/decide", body) } }
        asks = asks.filterNot { it.id == id }
        changed()
    }

    // Protocol 3: the finished agent continues with this text (after the device check)
    fun replyDone(id: Int, text: String, sent: ((Boolean) -> Unit)? = null) = doneCall(id, JSONObject().put("done", id).put("reply", text.take(REPLY_MAX)), sent)

    // Let it stop now; the card goes
    fun dismissDone(id: Int) = doneCall(id, JSONObject().put("done", id).put("dismiss", true), null)

    // Protocol 4: command for a running session (after the device check); the laptop delivers it at
    // a held Stop now, else at the session's next Stop. sent: reached the laptop, on main
    fun command(handle: Int, text: String, sent: ((Boolean) -> Unit)? = null) {
        sentCommand = handle to text
        val body = JSONObject().put("queue", JSONObject().put("session", handle).put("text", text.trim().take(REPLY_MAX)))
        out.execute {
            val ok = key()?.let { reach(it, "/phone/decide", body) } != null
            main.post { sent?.invoke(ok) }
        }
    }

    // Take a queued command back; no check needed, it only stops something
    fun cancelCommand(id: Int) {
        val body = JSONObject().put("queue_cancel", id)
        out.execute { key()?.let { reach(it, "/phone/decide", body) } }
        runs = runs.map { r -> if (r.queue.none { it.id == id }) r else r.withQueue(r.queue.filterNot { it.id == id }) }
        changed()
    }

    // Own thread: a slow chat read never holds up a command or an answer
    private val talk = Executors.newSingleThreadExecutor()

    // Protocol 5: conversation items of a session after seq (-1: the latest ones); null on main when unreachable
    fun chat(handle: Int, after: Long, done: (ChatBatch?) -> Unit) {
        val body = JSONObject().put("chat", JSONObject().put("session", handle).put("after", after))
        talk.execute {
            val r = key()?.let { reach(it, "/phone/decide", body) }
            val c = r?.optJSONObject("chat")
            val batch = if (c == null || c.optInt("session", -1) != handle) null else {
                val a = c.optJSONArray("items") ?: JSONArray()
                ChatBatch((0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
                    ChatLine(it.optLong("seq", -1L), it.optString("role"), it.optString("text"), it.optLong("at"))
                }.filter { it.seq >= 0 && it.text.isNotEmpty() }, c.optBoolean("off"), c.optBoolean("reset"))
            }
            main.post { done(batch) }
        }
    }

    private fun doneCall(id: Int, body: JSONObject, sent: ((Boolean) -> Unit)?) {
        out.execute {
            val ok = key()?.let { reach(it, "/phone/decide", body) } != null
            main.post { sent?.invoke(ok) }
        }
        done = done.filterNot { it.id == id }
        changed()
    }

    // Phone clipboard or shared text to the laptop clipboard; false when away
    fun clip(text: String, from: String = "clip"): Boolean {
        if (!linked || text.isEmpty()) return false
        send(JSONObject().put("clip", JSONObject().put("text", cut(text, CLIP_MAX)).put("from", from)))
        return true
    }

    // At most max UTF-8 bytes, never half a character
    private fun cut(s: String, max: Int): String {
        if (s.toByteArray().size <= max) return s
        var lo = 0
        var hi = minOf(s.length, max)
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (s.substring(0, mid).toByteArray().size <= max) lo = mid else hi = mid - 1
        }
        if (lo > 0 && Character.isHighSurrogate(s[lo - 1])) lo--
        return s.substring(0, lo)
    }

    // Fire and forget; dropped while away
    private fun send(body: JSONObject) {
        if (!linked) return
        val gen = epoch
        out.execute { if (gen == epoch) key()?.let { reach(it, "/phone/push", body) } }
    }

    // Every 5%, plug changes, low end
    fun battery(level: Int, charging: Boolean) {
        if (level < 0) return
        val moved = lastLevel < 0 || kotlin.math.abs(level - lastLevel) >= 5 || charging != lastCharging || (level <= 20 && level != lastLevel)
        lastLevel = level
        lastCharging = charging
        if (moved && online) send(JSONObject().put("battery", JSONObject().put("level", level).put("charging", charging)))
    }

    fun notif(key: String, pkg: String, app: String, title: String, text: String, icon: Bitmap?) {
        if (!linked || !sendNotifs || !online) return
        val n = JSONObject().put("key", key).put("pkg", pkg).put("app", app).put("title", title.take(120)).put("text", text.take(400))
        // App icon once per app
        if (icon != null && synchronized(iconsSent) { iconsSent.add(pkg) }) {
            val small = Bitmap.createScaledBitmap(icon, 64, 64, true)
            val png = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            n.put("icon", Base64.encodeToString(png, Base64.NO_WRAP))
        }
        send(JSONObject().put("notif", n))
    }

    fun removed(key: String) {
        if (linked && sendNotifs && online) send(JSONObject().put("removed", key))
    }

    fun otp(app: String, code: String) {
        if (linked && sendOtp) send(JSONObject().put("otp", JSONObject().put("app", app).put("code", code)))
    }

    // Phone to laptop, one file after another
    fun put(p: Parcel) {
        val m = Move("out:" + System.nanoTime(), p.name, p.size, true, name)
        m.end = { p.close() }
        if (p.repeats) m.again = { moves.set(m, Move.State.Queued); post(m, p) }
        moves.add(m)
        post(m, p)
    }

    private fun post(m: Move, p: Parcel) = sending.execute {
        if (m.stop) return@execute
        moves.set(m, Move.State.Running)
        val ok = m.size <= MAX && try { p.stream().use { push(m, it) } } catch (_: Exception) { false }
        when {
            ok -> { p.close(); moves.drop(m); main.post { onSent?.invoke(m, p) } }
            m.stop -> p.close()
            else -> {
                if (!p.repeats) p.close()
                moves.set(m, Move.State.Failed, if (m.size > MAX) R.string.move_big else if (online) R.string.move_cut else R.string.move_away)
                main.post { onSent?.invoke(m, null) }
            }
        }
    }

    private fun push(m: Move, s: java.io.InputStream): Boolean {
        val k = key() ?: return false
        val id = ByteArray(12).also { rng.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val buf = ByteArray(CHUNK)
        var off = 0L
        do {
            var n = 0
            while (n < CHUNK) { val r = s.read(buf, n, CHUNK - n); if (r <= 0) break; n += r }
            val body = JSONObject().put("id", id).put("name", m.name).put("size", m.size).put("offset", off).put("data", Base64.encodeToString(buf, 0, n, Base64.NO_WRAP))
            var r: JSONObject? = null
            for (attempt in 0 until 3) { if (m.stop) return false; r = reach(k, "/phone/put", body, 20000); if (r != null) break }
            if (r == null || !r.optBoolean("ok") || (n == 0 && m.size > 0)) return false
            off += n
            m.sent = off
        } while (off < m.size)
        return true
    }

    // Chunks into a stream; true when whole
    private fun fetch(k: ByteArray, id: Int, m: Move, os: java.io.OutputStream): Boolean {
        var off = 0L
        while (true) {
            var r: JSONObject? = null
            for (attempt in 0 until 3) { if (m.stop) return false; r = reach(k, "/phone/get", JSONObject().put("id", id).put("offset", off), 20000); if (r != null) break }
            if (r == null || !r.optBoolean("ok")) return false
            val data = Base64.decode(r.optString("data"), Base64.NO_WRAP)
            os.write(data)
            off += data.size
            m.sent = off
            if (r.optBoolean("done")) return off == m.size
        }
    }

    // Android 8 and 9: into the shelf
    private fun pullOld(k: ByteArray, m: Move, id: Int): Uri? {
        val dir = java.io.File(context.cacheDir, "in").apply { mkdirs() }
        val tmp = java.io.File(dir, m.name.replace('/', '_'))
        try {
            if (!tmp.outputStream().use { fetch(k, id, m, it) }) return null
            val shelf = Shelf(context)
            return shelf.addFile(Uri.fromFile(tmp), m.peer.ifEmpty { where })?.let { shelf.uriOf(it) }
        } catch (_: Exception) { return null } finally { tmp.delete() }
    }

    // Into Download/Tepi, visible once whole
    @TargetApi(29)
    private fun pullNew(k: ByteArray, m: Move, id: Int): Uri? {
        val res = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, m.name)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Tepi")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = try { res.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) } catch (_: Exception) { null } ?: return null
        val ok = try {
            res.openOutputStream(uri)?.use { fetch(k, id, m, it) } == true &&
                res.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) > 0
        } catch (_: Exception) { false }
        if (!ok) try { res.delete(uri, null, null) } catch (_: Exception) { }
        return if (ok) uri else null
    }

    // Laptop to phone
    private fun pull(m: Move, id: Int) {
        if (m.stop) return
        val k = key() ?: return
        if (m.size > MAX) { lost(m, R.string.move_big); return }
        if (Environment.getExternalStorageDirectory().usableSpace < m.size + SPARE) { lost(m, R.string.move_full); return }
        moves.set(m, Move.State.Running)
        val uri = if (Build.VERSION.SDK_INT < 29) pullOld(k, m, id) else pullNew(k, m, id)
        if (uri == null) { failed(m); return }
        moves.drop(m)
        main.post { onFile?.invoke(m, uri) }
    }

    // Private ranges only; never the internet
    private fun isLan(ip: String): Boolean {
        val p = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31)
    }

    companion object {
        const val MAX = 500L * 1024 * 1024
        private const val SPARE = 50L * 1024 * 1024
        const val CHUNK = 384 * 1024
        // Clipboard text each way, UTF-8 bytes
        const val CLIP_MAX = 64 * 1024
        const val REPLY_MAX = 4000
        private const val DONE_AT = "pc.done.at"
        private const val CLIP_ID = "pc.clip.id"
        // How often Wi-Fi is tried again while on the relay
        private const val LAN_RETRY = 3L * 60 * 1000
        private val RELAY_PATH = Regex("^(/[A-Za-z0-9_~-][A-Za-z0-9._~-]*)*/x/[0-9a-f]{32}$")
    }
}
