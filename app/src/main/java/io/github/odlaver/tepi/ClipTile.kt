package io.github.odlaver.tepi

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile as QsTile
import android.service.quicksettings.TileService

// Quick Settings: this phone's clipboard to the laptop, read while ClipSend is in front
class ClipTile : TileService() {
    // Listener asleep: judge by the saved pairing
    private fun linked(): Boolean {
        val pc = Listener.instance?.pc
        if (pc != null) return pc.linked
        val p = Prefs(this)
        return p.str("pc.host", "").isNotEmpty() || p.str("pc.relay", "").isNotEmpty()
    }

    override fun onStartListening() {
        Listener.revive(this)
        qsTile?.apply {
            state = if (linked()) QsTile.STATE_INACTIVE else QsTile.STATE_UNAVAILABLE
            updateTile()
        }
    }

    override fun onClick() {
        if (!linked()) { onStartListening(); return }
        // Locked: unlock first, the clipboard is personal
        if (isLocked) unlockAndRun { go() } else go()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun go() {
        val i = Intent(this, ClipSend::class.java).putExtra(ClipSend.GUARD, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 2, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else startActivityAndCollapse(i)
    }
}
