package com.walker.walkerinfo.data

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
    suspend fun speak(context: Context, text: String) {
        if (text.isBlank()) return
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
