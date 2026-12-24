package com.walker.walkerinfo.data

import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/** Speaks [text] with the system TTS voice, suspending until the utterance
 *  finishes (or fails/times out). Used by the background alert workers and
 *  the Settings test-voice preview. Fails silently if no voice is available. */
object Speaker {
    /** True when Do Not Disturb (or any interruption filter) is currently on.
     *  Falls back to silent/vibrate ringer mode, since some quiet modes
     *  (e.g. scheduled silent at night) don't raise the interruption filter
     *  that third-party apps can read. */
    fun isDndOn(context: Context): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java)
        val filterDnd = runCatching {
            nm?.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        }.getOrDefault(false)
        if (filterDnd) return true
        val am = context.getSystemService(android.media.AudioManager::class.java)
        return runCatching { am?.ringerMode != android.media.AudioManager.RINGER_MODE_NORMAL }.getOrDefault(false)
    }

    /** Global "Respect Do Not Disturb" preference (Settings → Notifications). */
    fun honorDndEnabled(context: Context): Boolean =
        context.getSharedPreferences("walker_prefs", Context.MODE_PRIVATE).getBoolean("speak_honor_dnd", false)

    fun setHonorDndEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences("walker_prefs", Context.MODE_PRIVATE).edit().putBoolean("speak_honor_dnd", enabled).apply()
    }

    suspend fun speak(context: Context, text: String, userInitiated: Boolean = false) {
        if (text.isBlank()) return
        if (!userInitiated && honorDndEnabled(context) && isDndOn(context)) return
        withTimeoutOrNull(25_000) {
            suspendCancellableCoroutine<Unit> { cont ->
                var tts: TextToSpeech? = null
                var finished = false
                fun finish() {
                    if (finished) return
                    finished = true
                    runCatching { tts?.stop() }
                    runCatching { tts?.shutdown() }
                    if (cont.isActive) cont.resume(Unit)
                }
                tts = TextToSpeech(context.applicationContext) { status ->
                    if (finished) return@TextToSpeech
                    if (status != TextToSpeech.SUCCESS) {
                        finish()
                        return@TextToSpeech
                    }
                    val langResult = tts?.setLanguage(Locale.getDefault())
                    if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                        finish()
                        return@TextToSpeech
                    }
                    val params = Bundle().apply { putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "walker-alert") }
                    val res = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, "walker-alert")
                    if (res != TextToSpeech.SUCCESS) finish()
                }
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) = finish()
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) = finish()
                    override fun onError(utteranceId: String?, errorCode: Int) = finish()
                })
                cont.invokeOnCancellation {
                    runCatching { tts?.stop() }
                    runCatching { tts?.shutdown() }
                }
            }
        }
    }
}
