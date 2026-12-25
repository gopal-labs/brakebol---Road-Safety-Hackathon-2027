package com.brakebol.app.ride

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

sealed interface ListenResult {
    data class Heard(val alternatives: List<String>) : ListenResult
    data class Failed(val message: String, val retryable: Boolean) : ListenResult
    data object NoPermission : ListenResult
    data object Unavailable : ListenResult
}

/**
 * Android SpeechRecognizer in Hindi (hi-IN, English understood too) for the hands-free after-ride questions.
 * Used ONLY after a ride, when the rider is stationary, and only when the rider turned on voice answers and granted
 * the microphone. One listening window at a time; on-screen buttons always remain as the fallback.
 */
@Singleton
class VoiceListener @Inject constructor(@ApplicationContext private val ctx: Context) {
    fun hasPermission() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun available() = SpeechRecognizer.isRecognitionAvailable(ctx)

    suspend fun listen(timeoutMs: Long = 9_000): ListenResult {
        if (!hasPermission()) return ListenResult.NoPermission
        if (!available()) return ListenResult.Unavailable
        return withContext(Dispatchers.Main) {
            var recognizer: SpeechRecognizer? = null
            try {
                withTimeoutOrNull<ListenResult>(timeoutMs) {
                    suspendCancellableCoroutine<ListenResult> { cont ->
                        val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
                        recognizer = sr
                        sr.setRecognitionListener(object : RecognitionListener {
                            override fun onResults(results: Bundle) {
                                val list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                                if (cont.isActive) cont.resume(if (list.isEmpty()) ListenResult.Failed("Didn't catch that", true) else ListenResult.Heard(list))
                            }
                            override fun onError(error: Int) {
                                val (msg, retry) = when (error) {
                                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that" to true
                                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission missing" to false
                                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                        "Speech recognition needs internet on this phone (or an offline Hindi pack)" to false
                                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recogniser busy" to true
                                    SpeechRecognizer.ERROR_AUDIO -> "Microphone error" to false
                                    else -> "Speech recognition error $error" to (error != SpeechRecognizer.ERROR_CLIENT)
                                }
                                if (cont.isActive) cont.resume(ListenResult.Failed(msg, retry))
                            }
                            override fun onReadyForSpeech(params: Bundle?) {}
                            override fun onBeginningOfSpeech() {}
                            override fun onRmsChanged(rmsdB: Float) {}
                            override fun onBufferReceived(buffer: ByteArray?) {}
                            override fun onEndOfSpeech() {}
                            override fun onPartialResults(partialResults: Bundle?) {}
                            override fun onEvent(eventType: Int, params: Bundle?) {}
                        })
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
                            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200)
                            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
                        runCatching { sr.startListening(intent) }.onFailure {
                            Timber.w(it, "startListening failed")
                            if (cont.isActive) cont.resume(ListenResult.Failed("Could not start listening", false))
                        }
                        cont.invokeOnCancellation { runCatching { sr.cancel() } }
                    }
                } ?: ListenResult.Failed("No answer heard", true)
            } finally {
                runCatching { recognizer?.cancel(); recognizer?.destroy() }
            }
        }
    }
}
