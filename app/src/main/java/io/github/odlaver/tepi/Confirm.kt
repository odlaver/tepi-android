package io.github.odlaver.tepi

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal

// Fingerprint or lock before an Allow, a plan approval, or a reply that makes an agent act
class Confirm : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(ID, -1)
        val what = intent.getStringExtra(WHAT).orEmpty()
        val pc = Listener.instance?.pc
        if (id < 0 || pc == null) { finish(); return }
        if (Build.VERSION.SDK_INT < 29) { if (savedInstanceState == null) lockScreen(what); return }
        val b = BiometricPrompt.Builder(this)
            .setTitle(getString(title()))
            .setSubtitle(brief(what))
        if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        else @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
        b.build().authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                go(pc, id)
                finish()
            }
            override fun onAuthenticationError(code: Int, msg: CharSequence?) = finish()
        })
    }

    private fun title() = when {
        intent.hasExtra(COMMAND) -> R.string.cmd_confirm
        intent.hasExtra(REPLY) -> R.string.done_reply_confirm
        else -> R.string.allow_title
    }

    // What the check unlocks
    private fun go(pc: Pc, id: Int) {
        val reply = intent.getStringExtra(REPLY)
        val command = intent.getStringExtra(COMMAND)
        when {
            command != null -> pc.command(id, command) { ok ->
                android.widget.Toast.makeText(applicationContext, getString(if (ok) R.string.cmd_sent else R.string.cmd_failed), android.widget.Toast.LENGTH_SHORT).show()
            }
            reply != null -> pc.replyDone(id, reply) { ok -> if (!ok) android.widget.Toast.makeText(applicationContext, getString(R.string.done_reply_failed), android.widget.Toast.LENGTH_SHORT).show() }
            intent.getBooleanExtra(PLAN, false) -> pc.plan(id, true)
            else -> pc.decide(id, "allow", intent.getBooleanExtra(SEEN, false), intent.getBooleanExtra(SIMILAR, false))
        }
    }

    // Android 8 and 9: system lock screen
    @Suppress("DEPRECATION")
    private fun lockScreen(what: String) {
        val km = getSystemService(android.app.KeyguardManager::class.java)
        val i = km.createConfirmDeviceCredentialIntent(getString(title()), brief(what))
        if (i == null) { finish(); return }
        startActivityForResult(i, 1)
    }

    @Deprecated("Activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val id = intent.getIntExtra(ID, -1)
        val pc = Listener.instance?.pc
        if (requestCode == 1 && resultCode == RESULT_OK && id >= 0 && pc != null) go(pc, id)
        finish()
    }

    // System dialog fits two lines
    private fun brief(s: String) = if (s.length > 120) s.take(119) + "…" else s

    companion object {
        const val ID = "id"
        const val WHAT = "what"
        const val SEEN = "seen"
        // Approve a plan instead of allowing a request
        const val PLAN = "plan"
        // Allow the same tool and pattern for 10 minutes too
        const val SIMILAR = "similar"
        // Reply to a finished agent; ID is the finished turn
        const val REPLY = "reply"
        // Command for a running agent session (protocol 4); ID is the session handle
        const val COMMAND = "command"
    }
}
