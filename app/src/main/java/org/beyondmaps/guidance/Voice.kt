package org.beyondmaps.guidance

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Says the instructions with the phone's own voice, lowering the music meanwhile. */
class Voice(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes).build()
    private var engine: TextToSpeech? = null
    private var ready = false
    private var waiting: Pair<String, Locale>? = null
    private var count = 0

    fun say(text: String, locale: Locale) {
        val tts = engine
        if (tts == null) {
            waiting = text to locale
            engine = TextToSpeech(context) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) waiting?.let { (t, l) -> speak(t, l) }
                waiting = null
            }
            return
        }
        if (ready) speak(text, locale) else waiting = text to locale
    }

    private fun speak(text: String, locale: Locale) {
        val tts = engine ?: return
        if (tts.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) tts.setLanguage(Locale.ENGLISH)
        tts.setAudioAttributes(attributes)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = release()
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = release()
            override fun onStop(id: String?, interrupted: Boolean) = release()
        })
        audio.requestAudioFocus(focus)
        // A new instruction replaces the one being said: the old one is already behind.
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "${count++}")
    }

    private fun release() {
        if (engine?.isSpeaking != true) audio.abandonAudioFocusRequest(focus)
    }

    fun quiet() {
        engine?.stop()
        audio.abandonAudioFocusRequest(focus)
    }

    fun end() {
        quiet()
        engine?.shutdown()
        engine = null
        ready = false
        waiting = null
    }
}
