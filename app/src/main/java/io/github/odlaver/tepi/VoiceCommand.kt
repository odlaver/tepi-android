package io.github.odlaver.tepi

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import java.util.Locale

class VoiceCommand : Activity() {
    private var listening = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        listening = savedInstanceState?.getBoolean(LISTENING) == true
        if (listening) return
        AlertDialog.Builder(this)
            .setTitle(R.string.voice_music)
            .setMessage(R.string.voice_note)
            .setNegativeButton(R.string.cancel) { _, _ -> finish() }
            .setPositiveButton(R.string.voice_start) { _, _ -> listen() }
            .setOnCancelListener { finish() }
            .show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(LISTENING, listening)
        super.onSaveInstanceState(outState)
    }

    private fun listen() {
        listening = true
        val language = if (resources.configuration.locales[0].language in setOf("in", "id")) "id-ID" else "en-US"
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_prompt))
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try { startActivityForResult(request, REQUEST) }
        catch (_: ActivityNotFoundException) { listening = false; toast(R.string.voice_unavailable); finish() }
    }

    @Deprecated("System speech result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST && resultCode == RESULT_OK) {
            val phrase = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            val action = VoiceMusic.parse(phrase)
            toast(when {
                action == null -> R.string.voice_unknown
                Listener.instance?.voiceMusic(action) == true -> R.string.voice_done
                else -> R.string.voice_no_music
            })
        }
        finish()
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private companion object { const val REQUEST = 1; const val LISTENING = "voice.listening" }
}

object VoiceMusic {
    enum class Action { Pause, Play, Next, Previous }

    fun parse(raw: String): Action? = when (raw.lowercase(Locale.ROOT).trim().trimEnd('.', '!', '?')) {
        "jeda", "jeda lagu", "jeda musik", "pause lagu", "pause musik", "pause music", "pause song", "pause" -> Action.Pause
        "putar", "putar lagu", "putar musik", "lanjutkan", "lanjutkan lagu", "lanjutkan musik", "play lagu", "play musik", "play music", "play song", "resume music", "resume", "play" -> Action.Play
        "lagu berikutnya", "lagu selanjutnya", "musik berikutnya", "berikutnya", "lewati lagu", "skip lagu", "next lagu", "next music", "next song", "skip song", "next" -> Action.Next
        "lagu sebelumnya", "musik sebelumnya", "sebelumnya", "lagu sebelum", "previous lagu", "previous music", "previous song", "back song", "previous" -> Action.Previous
        else -> null
    }
}
