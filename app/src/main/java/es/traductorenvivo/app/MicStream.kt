package es.traductorenvivo.app

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import java.io.IOException

/**
 * Captura PCM 16 bits mono de un micrófono concreto y lo escribe en una tubería que lee el reconocedor
 * (`RecognizerIntent.EXTRA_AUDIO_SOURCE`). Así el reconocedor escucha el micro que elegimos y no el que decida el
 * sistema.
 *
 * Mientras [muted] está activo escribe silencio: la sesión del reconocedor sigue viva, pero no oye la propia voz
 * traducida (eco del altavoz del móvil).
 */
class MicStream(private val device: AudioDeviceInfo?, private val fromHeadset: Boolean) {

    val readSide: ParcelFileDescriptor
    private val writeSide: ParcelFileDescriptor
    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @Volatile var muted = false
    @Volatile private var running = false

    init {
        val pipe = ParcelFileDescriptor.createPipe()
        readSide = pipe[0]
        writeSide = pipe[1]
    }

    /** Arranca la captura; devuelve el dispositivo al que la ha enrutado el sistema (para el diagnóstico). */
    @SuppressLint("MissingPermission")
    fun start(): AudioDeviceInfo? {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder()
            .setAudioSource(
                if (fromHeadset) MediaRecorder.AudioSource.VOICE_COMMUNICATION
                else MediaRecorder.AudioSource.VOICE_RECOGNITION
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 4)
            .build()
        device?.let { r.setPreferredDevice(it) }
        r.startRecording()
        record = r
        running = true

        val out = ParcelFileDescriptor.AutoCloseOutputStream(writeSide)
        thread = Thread({
            val buf = ByteArray(minBuf)
            val silence = ByteArray(minBuf)
            try {
                while (running) {
                    val n = r.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    out.write(if (muted) silence else buf, 0, n)
                }
            } catch (_: IOException) {
                // El reconocedor cerró su lado de la tubería
            } finally {
                runCatching { out.close() }
            }
        }, "MicStream").apply { start() }

        return r.routedDevice
    }

    fun stop() {
        running = false
        thread?.join(500)
        record?.run {
            runCatching { stop() }
            release()
        }
        record = null
        runCatching { readSide.close() }
    }

    companion object {
        const val SAMPLE_RATE = 16000
    }
}
