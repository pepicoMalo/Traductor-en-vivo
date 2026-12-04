package es.traductorenvivo.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.io.File

/**
 * Voz sintética con salida a un dispositivo concreto. TextToSpeech no deja elegir la salida, así que sintetiza a un
 * fichero y lo reproduce un [MediaPlayer] con `setPreferredDevice` (altavoz del móvil o auriculares).
 * Las frases se encolan y suenan de una en una; [onBusy] avisa al empezar y al terminar la cola. Si se acumulan
 * frases (el hablante va más rápido que la voz), la voz acelera para no ir quedándose cada vez más atrás.
 *
 * `voiceComm` reproduce como llamada: es lo que va a los auriculares en modo comunicación y lo que el cancelador de
 * eco del sistema reconoce como eco cuando sale por el altavoz del móvil.
 */
class Speaker(
    private val context: Context,
    private val onBusy: (Boolean) -> Unit,
    private val log: (String) -> Unit,
) {
    private class Item(val text: String, val lang: Lang, val device: AudioDeviceInfo?, val voiceComm: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Item>()
    private var ready = false
    private var busy = false
    private var player: MediaPlayer? = null
    private var counter = 0

    private val tts: TextToSpeech = TextToSpeech(context) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (!ready) log("No se pudo iniciar la voz sintética")
        main.post { next() }
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                main.post { play(File(context.cacheDir, "$utteranceId.wav")) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                main.post { log("Error al sintetizar"); finishItem() }
            }
        })
    }

    private var current: Item? = null

    fun speak(text: String, lang: Lang, device: AudioDeviceInfo?, voiceComm: Boolean) {
        queue.addLast(Item(text, lang, device, voiceComm))
        if (!busy) next()
    }

    /** Comprueba que hay una voz del idioma que funciona sin conexión: texto para el registro y si la hay. */
    fun checkVoice(lang: Lang): Pair<String, Boolean> {
        if (!ready) return "Voz sintética ${lang.label}: aún iniciándose" to false
        val v = offlineVoice(lang)
        return if (v != null) "Voz sintética ${lang.label}: ${v.name}" to true
        else "Voz sintética ${lang.label}: no hay voz sin conexión; instálala en Ajustes > Sistema > Idiomas > Salida de texto a voz" to false
    }

    private fun offlineVoice(lang: Lang): Voice? = tts.voices.orEmpty()
        .filter {
            it.locale.language == lang.locale.language && !it.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
        }
        .sortedWith(compareBy({ it.locale.country != lang.locale.country }, { -it.quality }))
        .firstOrNull()

    private fun next() {
        if (!ready || busy) return
        val item = queue.removeFirstOrNull() ?: return
        busy = true
        current = item
        onBusy(true)
        val voice = offlineVoice(item.lang)
        if (voice != null) tts.voice = voice else tts.language = item.lang.locale
        // Frases que esperan detrás de esta: cada una acelera la voz un 20 %, hasta 1,8 veces
        tts.setSpeechRate(minOf(1f + 0.2f * queue.size, MAX_RATE))
        val id = "utt${counter++ % 4}"
        tts.synthesizeToFile(item.text, null, File(context.cacheDir, "$id.wav"), id)
    }

    private fun play(file: File) {
        val item = current ?: return
        val usage = if (item.voiceComm) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(file.absolutePath)
            item.device?.let { mp.setPreferredDevice(it) }
            mp.setOnCompletionListener { finishItem() }
            mp.setOnErrorListener { _, what, _ -> log("Error al reproducir ($what)"); finishItem(); true }
            mp.prepare()
            mp.start()
            mp.routedDevice?.let { log("  ↳ suena por ${it.productName} (tipo ${it.type})") }
        } catch (e: Exception) {
            log("Error al reproducir: ${e.message}")
            finishItem()
        }
    }

    private fun finishItem() {
        player?.release()
        player = null
        current = null
        busy = false
        if (queue.isEmpty()) onBusy(false) else next()
    }

    fun stop() {
        queue.clear()
        tts.stop()
        if (busy) finishItem()
    }

    fun shutdown() {
        stop()
        tts.shutdown()
    }

    private companion object {
        const val MAX_RATE = 1.8f
    }
}
