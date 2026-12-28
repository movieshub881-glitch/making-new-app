package com.custom.novahelper

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale

class VoiceBridge(context: Context) {

  private val appContext = context.applicationContext
  private val mainHandler = Handler(Looper.getMainLooper())

  private var speechRecognizer: SpeechRecognizer? = null
  private var ttsReady = false
  private var pendingSpeech: String? = null

  private var textToSpeech: TextToSpeech? = null

  init {
    textToSpeech = TextToSpeech(appContext) { status ->
      if (status == TextToSpeech.SUCCESS) {
        val engine = textToSpeech
        val result = engine?.setLanguage(Locale.getDefault())
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
          engine.setLanguage(Locale.US)
        }
        ttsReady = true
        val queued = pendingSpeech
        pendingSpeech = null
        if (!queued.isNullOrBlank()) {
          speak(queued)
        }
      }
    }
  }

  fun speak(message: String) {
    val clean = message.trim()
    if (clean.isEmpty()) return
    if (!ttsReady) {
      pendingSpeech = clean
      return
    }
    textToSpeech?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "nova_${System.currentTimeMillis()}")
  }

  fun stopSpeaking() {
    pendingSpeech = null
    if (ttsReady) {
      textToSpeech?.stop()
    }
  }

  fun startListening(
    onPartial: (String) -> Unit = {},
    onResult: (String) -> Unit,
    onError: (String) -> Unit,
  ) {
    mainHandler.post {
      if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
        onError("Speech recognition service unavailable on this device.")
        return@post
      }

      speechRecognizer?.destroy()
      val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
      speechRecognizer = recognizer

      recognizer.setRecognitionListener(object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onPartialResults(partialResults: Bundle?) {
          val text = partialResults
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            .orEmpty()
          if (text.isNotBlank()) onPartial(text)
        }

        override fun onResults(results: Bundle?) {
          val spoken = results
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            .orEmpty()
            .trim()
          if (spoken.isEmpty()) {
            onError("No speech recognized.")
          } else {
            onResult(spoken)
          }
        }

        override fun onError(error: Int) {
          onError(errorDescription(error))
        }
      })

      val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
      }
      recognizer.startListening(intent)
    }
  }

  fun stopListening() {
    mainHandler.post {
      speechRecognizer?.stopListening()
    }
  }

  fun release() {
    stopSpeaking()
    ttsReady = false
    textToSpeech?.shutdown()
    textToSpeech = null
    mainHandler.post {
      speechRecognizer?.destroy()
      speechRecognizer = null
    }
  }

  private fun errorDescription(code: Int): String = when (code) {
    SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required"
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech network error"
    SpeechRecognizer.ERROR_NO_MATCH -> "Could not understand speech"
    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech input detected"
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy"
    else -> "Speech recognition error ($code)"
  }
}
