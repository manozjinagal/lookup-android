package com.lookup.app

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.widget.Toast
import java.util.Locale

/** Plays real recordings when we have one, otherwise the phone's text-to-speech voice. */
class Speaker(private val context: Context) : TextToSpeech.OnInitListener {

    private val tts = TextToSpeech(context.applicationContext, this)
    private var ready = false
    private var pending: Pair<String, Locale>? = null
    private var player: MediaPlayer? = null

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        pending?.let { (text, locale) -> speak(text, locale) }
        pending = null
    }

    fun speakEnglish(text: String, audioUrl: String?) {
        if (audioUrl != null) playUrl(audioUrl) { speak(text, Locale.US) }
        else speak(text, Locale.US)
    }

    fun speakHindi(text: String) = speak(text, Locale("hi", "IN"))

    private fun speak(text: String, locale: Locale) {
        if (!ready) {
            pending = text to locale
            return
        }
        val result = tts.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            Toast.makeText(context, R.string.voice_missing, Toast.LENGTH_LONG).show()
            return
        }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "lookup")
    }

    private fun playUrl(url: String, fallback: () -> Unit) {
        stopPlayer()
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(url)
            mp.setOnPreparedListener { it.start() }
            mp.setOnCompletionListener { stopPlayer() }
            mp.setOnErrorListener { _, _, _ ->
                stopPlayer()
                fallback()
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            stopPlayer()
            fallback()
        }
    }

    private fun stopPlayer() {
        player?.let {
            runCatching { it.release() }
        }
        player = null
    }

    fun shutdown() {
        stopPlayer()
        tts.stop()
        tts.shutdown()
    }
}
