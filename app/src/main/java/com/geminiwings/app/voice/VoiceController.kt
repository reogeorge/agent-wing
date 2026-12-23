package com.geminiwings.app.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

class VoiceController(private val context: Context) {

    private var tts: TextToSpeech? = null
    private val ttsReady = CompletableDeferred<Boolean>()
    private var activeRecognizer: SpeechRecognizer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            val ok = status == TextToSpeech.SUCCESS
            if (ok) {
                tts?.language = Locale.getDefault()
            }
            if (!ttsReady.isCompleted) {
                ttsReady.complete(ok)
            }
        }
    }

    fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun speakAndWait(text: String, timeoutMs: Long = 15_000L) {
        val clean = text.trim()
        if (clean.isEmpty()) return

        val ready = withTimeoutOrNull(3_000L) { ttsReady.await() } ?: false
        if (!ready) return

        val engine = tts ?: return
        val utteranceId = UUID.randomUUID().toString()

        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Unit> { cont ->
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}

                    override fun onDone(id: String?) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resume(Unit)
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resume(Unit)
                        }
                    }

                    override fun onError(id: String?, errorCode: Int) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resume(Unit)
                        }
                    }
                })

                cont.invokeOnCancellation {
                    engine.stop()
                }

                val result = engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                if (result == TextToSpeech.ERROR && cont.isActive) {
                    cont.resume(Unit)
                }
            }
        }
    }

    fun stopSpeaking() {
        runCatching { tts?.stop() }
    }

    suspend fun listenOnce(promptHint: String? = null, timeoutMs: Long = 12_000L): Result<String> {
        if (!hasMicPermission()) {
            return Result.failure(SecurityException("Microphone permission not granted"))
        }

        // Stop any ongoing TTS before opening the mic so it doesn't hear itself.
        stopSpeaking()

        val result = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main.immediate) {
                if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                    return@withContext Result.failure(
                        IllegalStateException("Speech recognition is not available on this device")
                    )
                }

                cancelListeningInternal()

                suspendCancellableCoroutine<Result<String>> { cont ->
                    val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
                    activeRecognizer = recognizer

                    fun cleanup() {
                        if (activeRecognizer === recognizer) {
                            activeRecognizer = null
                        }
                        runCatching {
                            recognizer.cancel()
                            recognizer.destroy()
                        }
                    }

                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {}
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}

                        override fun onError(error: Int) {
                            cleanup()
                            if (cont.isActive) {
                                cont.resume(Result.failure(IllegalStateException(errorMessage(error))))
                            }
                        }

                        override fun onResults(results: Bundle?) {
                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val best = matches?.firstOrNull()?.trim().orEmpty()
                            cleanup()
                            if (cont.isActive) {
                                if (best.isNotEmpty()) {
                                    cont.resume(Result.success(best))
                                } else {
                                    cont.resume(Result.failure(IllegalStateException("No speech detected")))
                                }
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })

                    cont.invokeOnCancellation {
                        if (Looper.myLooper() == Looper.getMainLooper()) {
                            cleanup()
                        } else {
                            mainHandler.post { cleanup() }
                        }
                    }

                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                        )
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                        if (!promptHint.isNullOrBlank()) {
                            putExtra(RecognizerIntent.EXTRA_PROMPT, promptHint)
                        }
                    }

                    runCatching {
                        recognizer.startListening(intent)
                    }.onFailure { err ->
                        cleanup()
                        if (cont.isActive) {
                            cont.resume(Result.failure(err))
                        }
                    }
                }
            }
        }

        if (result == null) {
            withContext(Dispatchers.Main.immediate) {
                cancelListeningInternal()
            }
            return Result.failure(IllegalStateException("Listening timed out"))
        }

        return result
    }

    suspend fun cancelListening() {
        withContext(Dispatchers.Main.immediate) {
            cancelListeningInternal()
        }
    }

    private fun cancelListeningInternal() {
        val recognizer = activeRecognizer ?: return
        activeRecognizer = null
        runCatching {
            recognizer.cancel()
            recognizer.destroy()
        }
    }

    fun release() {
        runCatching {
            mainHandler.post { cancelListeningInternal() }
        }
        runCatching {
            tts?.stop()
            tts?.shutdown()
            tts = null
        }
    }

    private fun errorMessage(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
        SpeechRecognizer.ERROR_CLIENT -> "Speech client error"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Missing microphone permission"
        SpeechRecognizer.ERROR_NETWORK -> "Network error during speech recognition"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition network timeout"
        SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer busy"
        SpeechRecognizer.ERROR_SERVER -> "Speech recognition server error"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard"
        else -> "Speech error ($code)"
    }
}
