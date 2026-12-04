package es.traductorenvivo.app

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.os.Bundle
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Escucha continua de un lado con el reconocedor en el dispositivo (sin conexión), alimentado con el audio de
 * [MicStream]. Usa una sesión segmentada: cada frase llega por [onText] y la sesión sigue hasta que se para. Si el
 * reconocedor cierra la sesión (silencio largo, error recuperable, o no admite sesiones segmentadas y devuelve un
 * resultado normal), se abre otra sola mientras siga activa. El micro no se para entre sesiones: lo dicho mientras
 * tanto espera en [MicStream] y se reconoce en la sesión siguiente.
 *
 * Todo se llama desde el hilo principal (lo exige [SpeechRecognizer]).
 */
class Listener(
    private val context: Context,
    private val onText: (String) -> Unit,
    private val onPartial: (String) -> Unit,
    private val log: (String) -> Unit,
    private val onStopped: () -> Unit,
) {
    private var errorsInARow = 0
    private var recognizer: SpeechRecognizer? = null
    private var mic: MicStream? = null
    private var lang: Lang? = null
    private var active = false
    private var warnedNotSegmented = false

    var muted: Boolean
        get() = mic?.muted ?: false
        set(value) { mic?.muted = value }

    /** Segundos de audio pendientes de reconocer (cuánto se va retrasando). */
    val backlogSeconds: Float get() = mic?.backlogSeconds ?: 0f

    fun start(lang: Lang, device: AudioDeviceInfo?, fromHeadset: Boolean, echoCancel: Boolean) {
        stop()
        this.lang = lang
        errorsInARow = 0
        active = true
        val m = MicStream(device, fromHeadset, echoCancel)
        val routed = m.start()
        mic = m
        log("Escuchando ${lang.label} por ${routed?.productName ?: "?"} (tipo ${routed?.type ?: "?"})")
        openSession()
    }

    fun stop() {
        active = false
        closeSession()
        mic?.stop()
        mic = null
    }

    private fun openSession() {
        val lang = lang ?: return
        val m = mic ?: return
        val rec = recognizer ?: createRecognizer(context)?.also {
            it.setRecognitionListener(callbacks)
            recognizer = it
        }
        if (rec == null) {
            log("No hay ningún reconocedor de voz disponible")
            stop()
            onStopped()
            return
        }
        val source = m.newSession()
        rec.startListening(intentFor(lang).apply {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, MicStream.SAMPLE_RATE)
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        })
        // El reconocedor ya tiene su copia; si guardáramos la nuestra, la tubería nunca daría error al cerrarse la
        // sesión y el escritor de MicStream se quedaría bloqueado
        source.close()
    }

    private fun closeSession() {
        recognizer?.run {
            cancel()
            destroy()
        }
        recognizer = null
        mic?.endSession()
    }

    private fun reopen() {
        closeSession()
        if (!active) return
        try {
            openSession()
        } catch (e: Exception) {
            log("No se pudo seguir escuchando: $e")
            stop()
            onStopped()
        }
    }

    private fun deliver(text: String) {
        if (text.isEmpty()) return
        errorsInARow = 0
        onText(text)
    }

    private fun firstResult(b: Bundle?) =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

    private val callbacks = object : RecognitionListener {
        override fun onSegmentResults(segmentResults: Bundle) {
            deliver(firstResult(segmentResults))
        }

        override fun onEndOfSegmentedSession() = reopen()

        override fun onResults(results: Bundle?) {
            if (!warnedNotSegmented) {
                warnedNotSegmented = true
                log("El reconocedor cierra la sesión tras cada frase: se reabre sola sin perder audio")
            }
            deliver(firstResult(results))
            reopen()
        }

        override fun onPartialResults(partialResults: Bundle?) {
            firstResult(partialResults).takeIf { it.isNotEmpty() }?.let(onPartial)
        }

        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> reopen()
                else -> {
                    log("Error del reconocedor: ${errorName(error)}")
                    // Evita un bucle de reaperturas si el error se repite sin que llegue ninguna frase
                    errorsInARow++
                    if (errorsInARow >= 5 ||
                        error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
                        error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                        error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                    ) {
                        log("Escucha parada")
                        stop()
                        onStopped()
                    } else reopen()
                }
            }
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    companion object {
        fun intentFor(lang: Lang) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.tag)
            // Para el reconocedor normal: usa el modelo local si el idioma está descargado
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }

        /**
         * Reconocedor en el dispositivo si el sistema lo ofrece; si no, el reconocedor por defecto (en Pixel, el de
         * Google), que funciona sin conexión con [RecognizerIntent.EXTRA_PREFER_OFFLINE] y el idioma descargado.
         */
        fun createRecognizer(context: Context): SpeechRecognizer? = when {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context) ->
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            SpeechRecognizer.isRecognitionAvailable(context) -> SpeechRecognizer.createSpeechRecognizer(context)
            else -> null
        }

        fun describeRecognizer(context: Context) = when {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> "Reconocedor: en el dispositivo"
            SpeechRecognizer.isRecognitionAvailable(context) -> "Reconocedor: el del sistema, en modo sin conexión"
            else -> "Reconocedor: ninguno disponible"
        }

        /**
         * Comprueba que el idioma está instalado en el reconocedor del dispositivo y, si no, pide al sistema que lo
         * descargue. [done] recibe el texto para el registro y si el idioma quedó instalado (hilo principal).
         */
        fun ensureModel(context: Context, lang: Lang, done: (String, Boolean) -> Unit) {
            val rec = createRecognizer(context)
            if (rec == null) {
                done("Este móvil no tiene ningún reconocedor de voz", false)
                return
            }
            val intent = intentFor(lang)
            rec.checkRecognitionSupport(intent, context.mainExecutor, object : RecognitionSupportCallback {
                override fun onSupportResult(support: RecognitionSupport) {
                    when {
                        support.installedOnDeviceLanguages.any { it.equals(lang.tag, true) } -> {
                            done("Voz ${lang.label}: instalada", true)
                            rec.destroy()
                        }
                        support.supportedOnDeviceLanguages.any { it.equals(lang.tag, true) } ||
                            support.pendingOnDeviceLanguages.any { it.equals(lang.tag, true) } -> {
                            done("Voz ${lang.label}: descargando…", false)
                            rec.triggerModelDownload(intent, context.mainExecutor, object : ModelDownloadListener {
                                override fun onProgress(completedPercent: Int) {}
                                override fun onSuccess() { done("Voz ${lang.label}: instalada", true); rec.destroy() }
                                override fun onScheduled() { done("Voz ${lang.label}: descarga programada por el sistema", false); rec.destroy() }
                                override fun onError(error: Int) { done("Voz ${lang.label}: error al descargar (${errorName(error)})", false); rec.destroy() }
                            })
                        }
                        else -> {
                            done("Voz ${lang.label}: el reconocedor del dispositivo no admite ${lang.tag}", false)
                            rec.destroy()
                        }
                    }
                }

                override fun onError(error: Int) {
                    done(
                        "Voz ${lang.label}: no se pudo comprobar (${errorName(error)}). Si al hablar no reconoce " +
                            "nada sin conexión, descarga el idioma en los ajustes de reconocimiento de voz del sistema",
                        false,
                    )
                    rec.destroy()
                }
            })
        }

        fun errorName(code: Int) = when (code) {
            SpeechRecognizer.ERROR_AUDIO -> "audio"
            SpeechRecognizer.ERROR_CLIENT -> "cliente"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "sin permiso de micrófono"
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "red"
            SpeechRecognizer.ERROR_NO_MATCH -> "sin coincidencias"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ocupado"
            SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "servicio"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "silencio"
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "idioma no admitido"
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "idioma no instalado"
            SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> "no se puede comprobar"
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "demasiadas peticiones"
            else -> "código $code"
        }
    }
}
