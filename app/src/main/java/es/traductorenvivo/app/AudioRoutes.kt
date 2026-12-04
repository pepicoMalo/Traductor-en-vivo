package es.traductorenvivo.app

import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Dispositivos de audio de cada lado.
 *
 * El micro de unos auriculares LE Audio solo se abre en modo comunicación con ellos como dispositivo de comunicación;
 * por eso [activate] los fija para toda la sesión. Cada captura y cada reproducción eligen luego su dispositivo con
 * `setPreferredDevice` (micro del móvil o de los auriculares, altavoz del móvil o auriculares).
 */
class AudioRoutes(private val am: AudioManager) {

    val phoneMic: AudioDeviceInfo? get() = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

    val phoneSpeaker: AudioDeviceInfo? get() = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

    val headsetMic: AudioDeviceInfo? get() = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }

    val headsetOut: AudioDeviceInfo? get() = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }

    /**
     * Activa el modo comunicación con los auriculares LE Audio. Sin ellos (modo prueba) lo activa con el altavoz del
     * móvil, que es lo que hace funcionar el cancelador de eco del sistema. Devuelve si hay auriculares LE Audio.
     */
    fun activate(): Boolean {
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        val devices = am.availableCommunicationDevices
        val ble = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
        if (ble != null && am.setCommunicationDevice(ble)) return true
        devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { am.setCommunicationDevice(it) }
        return false
    }

    fun release() {
        am.clearCommunicationDevice()
        am.mode = AudioManager.MODE_NORMAL
    }

    fun describe(): String {
        fun name(d: AudioDeviceInfo?) = d?.let { "${it.productName} (tipo ${it.type})" } ?: "no"
        return "Micro móvil: ${name(phoneMic)} · Altavoz móvil: ${name(phoneSpeaker)}\n" +
            "Micro auriculares LE: ${name(headsetMic)} · Salida auriculares LE: ${name(headsetOut)}\n" +
            "Comunicación: ${name(am.communicationDevice)}"
    }
}
