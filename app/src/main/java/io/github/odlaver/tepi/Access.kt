package io.github.odlaver.tepi

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.provider.Settings
import android.security.advancedprotection.AdvancedProtectionManager
import android.view.accessibility.AccessibilityEvent

// Window above the status bar; spots banks
class Access : AccessibilityService() {
    private var wide = false
    private var listening = false

    // App over the locked lyrics
    var over: ((String, String) -> Unit)? = null

    // Screen light revives a dropped listener
    private val light = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = Listener.revive(this@Access)
    }

    override fun onServiceConnected() {
        instance = this
        val prefs = Prefs(this)
        prefs.set(SEEN, true)
        if (prefs.bool(PAUSED, false) && System.currentTimeMillis() - prefs.sp.getLong(PAUSED_AT, 0L) in 0..REJOIN_MS) {
            disableSelf()
            return
        }
        // Later connections come from the user
        prefs.set(PAUSED, false)
        Bell.clear(this, NOTE)
        // Window changes of bank apps only
        serviceInfo = serviceInfo.apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            packageNames = BANKS
        }
        wide = false
        if (!listening) {
            val f = IntentFilter(Intent.ACTION_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(light, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(light, f)
            listening = true
        }
        Listener.revive(this)
        Listener.instance?.rehost()
    }

    // All apps under locked lyrics, else banks
    fun hear(all: Boolean) {
        if (all == wide) return
        val info = serviceInfo ?: return
        info.packageNames = if (all) null else BANKS
        serviceInfo = info
        wide = all
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg in BANKS) { stepAside(pkg); return }
        over?.invoke(pkg, event.className?.toString().orEmpty())
    }

    // Pause Accessibility for configured bank apps
    fun stepAside(pkg: String?) {
        val prefs = Prefs(this)
        if (paused(this)) return
        prefs.set(PAUSED, true)
        prefs.sp.edit().putLong(PAUSED_AT, System.currentTimeMillis()).apply()
        Listener.instance?.pauseForBank()
        disableSelf()
        val name = pkg?.let { try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(it, 0)).toString() } catch (_: Exception) { null } }
        val text = if (name != null) getString(R.string.bank_stepped_gone, name) else getString(R.string.bank_stepped_any_gone)
        InboxHistory(this).add("bank:${pkg.orEmpty()}:${System.currentTimeMillis()}", name ?: getString(R.string.bank_history_name), text, "", System.currentTimeMillis())
        Bell.note(this, getString(R.string.bank_off), text, tag = NOTE)
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        gone()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        gone()
        super.onDestroy()
    }

    private fun gone() {
        if (listening) { listening = false; try { unregisterReceiver(light) } catch (_: Exception) { } }
        over = null
        if (instance !== this) return
        instance = null
        Listener.instance?.rehost()
    }

    companion object {
        var instance: Access? = null
            private set

        const val PAUSED = "bank.paused"
        const val SEEN = "access.seen"
        private const val PAUSED_AT = "bank.paused.at"
        private const val REJOIN_MS = 10_000L
        private const val NOTE = "bank"

        // Known mobile banking apps
        val BANKS = arrayOf(
            // National and foreign banks
            "com.bca", "com.bca.mybca.omni.android", "id.co.bcasyariah.bsya", "id.bni.wondr", "src.com.bni", "id.co.bri.brimo",
            "id.bmri.livin", "com.mantap.pac", "co.id.bankbsi.superapp", "com.bsm.activity2", "id.co.btn.mobilebanking.android",
            "co.id.newmb.btnsyariah", "id.co.cimbniaga.mobile.android", "com.btpn.dc", "com.bankbtpns.mobilebanking",
            "net.myinfosys.PermataMobileX", "com.dbank.mobile", "com.ocbcnisp.onemobileapp", "id.com.uiux.mobile",
            "com.panin.mobilepanin", "com.panin.mypanin", "com.pactindo.mb.pdsb", "com.msmile.bankmega", "com.megasyariah",
            "com.maybank2u.life", "com.kasikorn.retail.mbanking.wap",
            "com.simas.mobile.SimobiPlus", "com.simas.mobile.SimobiPlusSyariah", "com.muamalatdin", "com.kbBukopin.Kbstar",
            "com.app.vioss4", "com.mnc.mbanking", "com.uob.id.digitalbank", "id.hsbc.hsbcindonesia", "com.dbs.id.pt.digitalbank",
            "com.sc.breezeid.banking", "co.id.myhana.app", "com.shinhan.global.id.bank", "com.dwidasa.bws.mb.android",
            "com.dwidasa.ctbc.mb.android", "com.dwidasa.ctbc.mb.android.v3", "com.dwidasa.bwk.mb.android", "com.daksa.dooeet",
            "com.sbii.mobileapps", "com.pactindo.revamp.bmi", "com.dwidasa.mb.jtrust", "co.id.okbank.app", "co.id.okbankmb.app",
            "com.dwidasa.bina.mb", "mayapada.mbank", "com.overo.capital.mb.bci", "com.victoriamobilebvic",
            "id.co.bankarthagraha.mobile_banking", "com.dwidasa.bss.mb.android", "com.dwidasa.index.mb.android",
            "com.bangga.mobilebanking", "mlpt.siemo.mobilebanking.bba", "com.aprisma.product.primemobile.mestika", "com.vdg.mind",
            // Digital banks
            "com.bcadigital.blu", "com.jago.digitalBanking", "id.co.bankbkemobile.digitalbank", "com.alloapp.yump", "com.bnc.finance",
            "id.co.linebank", "id.co.bankfama.android", "com.krom.android", "bjj.bank.digital.indo.prod", "id.co.bankraya.apps",
            "com.hibank.mobile", "com.nobubank.now", "com.senyumkubank.rekeningonline", "id.aladinbank.mobile", "id.bankina.digital",
            "id.co.bankmas.bebas.retail",
            // Regional banks
            "gurilap.bjbmobile", "com.bjbsmb", "com.mobilemaslahah", "id.co.bankbanten.mobile_banking", "com.dev.jakone.mbanking",
            "id.co.bankjateng.bimamobile", "mbank.diy", "com.dwidasa.bjtm.mb.android", "co.id.bankjatim.newjconnectmobile",
            "com.dwidasa.bpdbali.mb.android", "com.bankntbsyariah.mobilebanking", "com.dwidasa.bankntt.mb.nttmobile", "com.aceh.action",
            "mbank.sumut", "mbank.sumut.sumut_digital", "com.bn.mobilebanking", "mlpt.siemo.mobilebanking.riau",
            "com.dwidasa.jambi.mb.android", "com.dwidasa.jambisyariah.mb.android", "mbank.bengkulu", "mlpt.siemo.mobilebankingbsb",
            "id.co.banklampung.banklampung_mbank_mobile", "com.xlink.xmobilebankingadkalbar", "com.basys.kalteng",
            "id.co.bankkalsel.mobile_banking", "com.lst.Kaltimtara", "com.dwidasa.sulselbar.mb.android", "id.co.banksultra.mobilebanking",
            "id.co.mobile.banksultengsuperapps", "com.bsg.bsgtouch", "mbank.maluku", "com.bankpapua.mobilebanking",
        )

        // Marks without a time predate island removal
        fun paused(c: Context) = Prefs(c).let { it.bool(PAUSED, false) && it.sp.getLong(PAUSED_AT, 0L) > 0L }

        // Island back on overlay permission alone
        fun resume(c: Context, show: Boolean = false) {
            Prefs(c).set(PAUSED, false)
            if (show) Prefs(c).showBare = true
            Bell.clear(c, NOTE)
            Listener.instance?.rehost()
        }

        fun mayRestrictAccess() = Build.VERSION.SDK_INT >= 36

        fun advancedProtection(c: Context): Boolean? {
            if (Build.VERSION.SDK_INT < 36) return false
            return try { c.getSystemService(AdvancedProtectionManager::class.java)?.isAdvancedProtectionEnabled }
            catch (_: Exception) { null }
        }

        // Enabled in Settings, even if Android has not connected the service process
        fun enabled(c: Context): Boolean {
            if (Settings.Secure.getInt(c.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) return false
            val me = ComponentName(c, Access::class.java)
            val list = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            return list.split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        // Tepi's own switch, if offered
        fun openSettings(c: Context) {
            if (paused(c) && c is Activity) {
                AlertDialog.Builder(c)
                    .setTitle(R.string.bank_resume_title)
                    .setMessage(R.string.bank_resume_sub)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.bank_resume_go) { _, _ -> openSettingsNow(c) }
                    .show()
                return
            }
            openSettingsNow(c)
        }

        private fun openSettingsNow(c: Context) {
            val me = ComponentName(c, Access::class.java).flattenToString()
            val direct = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").putExtra(Intent.EXTRA_COMPONENT_NAME, me)
            for (i in listOf(direct, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))) {
                try {
                    c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    if (!paused(c)) return
                    resume(c)
                    return
                } catch (_: Exception) { }
            }
        }
    }
}
