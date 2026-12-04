package es.traductorenvivo.app

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/**
 * Captura PCM 16 bits mono de un micrófono concreto durante todo el turno y lo entrega al reconocedor por una tubería
 * (`RecognizerIntent.EXTRA_AUDIO_SOURCE`).
 *
 * El reconocedor cierra su sesión de vez en cuando (tras una pausa, un error...) y tarda un poco en abrir la siguiente.
 * Para no perder lo que se dice en ese hueco, la captura no se para nunca: un hilo lee el micro y encola el audio, y
 * otro lo escribe en la tubería de la sesión actual. Sin sesión, o si la tubería se cierra a mitad de una escritura, el
 * audio espera en la cola y se entrega a la siguiente sesión. El habla se retrasa, pero no se pierde.
 *
 * Con [echoCancel] usa la fuente de comunicación y el cancelador de eco del sistema, para que el micro no recoja la voz
 * traducida que sale por el altavoz del mismo móvil.
 */
class MicStream(
    private val device: AudioDeviceInfo?,
    private val fromHeadset: Boolean,
    private val echoCancel: Boolean,
) {
    private val queue = LinkedBlockingDeque<ByteArray>()
    private var record: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var captureThread: Thread? = null
    private var writerThread: Thread? = null
    private val lock = Object()
    private var sink: OutputStream? = null

    @Volatile private var running = false

    /** Escribe silencio en lugar del micro (solo si no hay cancelador de eco y el altavoz está al lado del micro). */
    @Volatile var muted = false

    /** Arranca la captura; devuelve el dispositivo al que la ha enrutado el sistema (para el diagnóstico). */
    @SuppressLint("MissingPermission")
    fun start(): AudioDeviceInfo? {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder()
            .setAudioSource(
                if (fromHeadset || echoCancel) MediaRecorder.AudioSource.VOICE_COMMUNICATION
                else MediaRecorder.AudioSource.VOICE_RECOGNITION
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf * 4, SAMPLE_RATE * 2))
            .build()
        device?.let { r.setPreferredDevice(it) }
        if (echoCancel && AcousticEchoCanceler.isAvailable()) {
            aec = AcousticEchoCanceler.create(r.audioSessionId)?.apply { enabled = true }
        }
        r.startRecording()
        record = r
        running = true

        captureThread = Thread({
            val chunk = minBuf
            while (running) {
                val buf = ByteArray(chunk)
                val n = r.read(buf, 0, buf.size)
                if (n <= 0) continue
                val data = if (muted) ByteArray(n) else if (n == buf.size) buf else buf.copyOf(n)
                queue.addLast(data)
                // Tope de seguridad: si el reconocedor no lee en mucho rato, se descarta lo más viejo
                while (queue.size * chunk > MAX_QUEUED_BYTES) queue.pollFirst()
            }
        }, "MicCapture").apply { start() }

        writerThread = Thread({
            while (running) {
                val data = queue.pollFirst(200, TimeUnit.MILLISECONDS) ?: continue
                val out = waitForSink()
                if (out == null) {
                    queue.addFirst(data)
                    continue
                }
                try {
                    out.write(data)
                } catch (_: IOException) {
                    // La sesión se cerró a mitad: el trozo vuelve a la cola para la siguiente
                    queue.addFirst(data)
                    synchronized(lock) { if (sink === out) sink = null }
                }
            }
        }, "MicWriter").apply { start() }

        return r.routedDevice
    }

    private fun waitForSink(): OutputStream? = synchronized(lock) {
        while (running && sink == null) lock.wait(200)
        sink
    }

    /** Abre una tubería nueva para una sesión del reconocedor; el audio pendiente se le entrega primero. */
    fun newSession(): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createPipe()
        synchronized(lock) {
            runCatching { sink?.close() }
            sink = ParcelFileDescriptor.AutoCloseOutputStream(write)
            lock.notifyAll()
        }
        return read
    }

    /** La sesión actual terminó: deja de escribir en su tubería (el audio sigue encolándose). */
    fun endSession() {
        synchronized(lock) {
            runCatching { sink?.close() }
            sink = null
        }
    }

    /** Segundos de audio que esperan a ser entregados al reconocedor (retraso acumulado). */
    val backlogSeconds: Float get() = queue.sumOf { it.size } / (SAMPLE_RATE * 2f)

    fun stop() {
        running = false
        endSession()
        synchronized(lock) { lock.notifyAll() }
        captureThread?.join(500)
        writerThread?.join(500)
        aec?.release()
        aec = null
        record?.run {
            runCatching { stop() }
            release()
        }
        record = null
        queue.clear()
    }

    companion object {
        const val SAMPLE_RATE = 16000

        /** 60 s de audio en cola como máximo. */
        private const val MAX_QUEUED_BYTES = SAMPLE_RATE * 2 * 60
    }
}
