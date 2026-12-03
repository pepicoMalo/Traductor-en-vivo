package es.traductorenvivo.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView

/**
 * Pantalla única: arriba el idioma del móvil, abajo el de los auriculares. Un toque en «Habla el móvil» o
 * «Hablan los auriculares» fija el turno, que se mantiene (frase tras frase) hasta tocar el otro botón o Parar.
 *
 * - Turno móvil: micro del móvil → idioma de arriba → traducción → auriculares.
 * - Turno auriculares: micro de los auriculares → idioma de abajo → traducción → altavoz del móvil.
 *
 * Sin auriculares LE Audio conectados funciona solo con el móvil (micro y altavoz del móvil en los dos turnos), para
 * probar reconocimiento y traducción.
 */
class MainActivity : Activity() {

    private enum class Side { PHONE, HEADSET }

    private lateinit var spinnerPhone: Spinner
    private lateinit var spinnerHeadset: Spinner
    private lateinit var btnPhone: Button
    private lateinit var btnHeadset: Button
    private lateinit var btnPrepare: Button
    private lateinit var status: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView

    private lateinit var routes: AudioRoutes
    private lateinit var listener: Listener
    private lateinit var speaker: Speaker
    private val translators = Translators()

    private var turn: Side? = null
    private var routesActive = false
    private var withHeadset = false

    private val phoneLang get() = spinnerPhone.selectedItem as Lang
    private val headsetLang get() = spinnerHeadset.selectedItem as Lang

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        spinnerPhone = findViewById(R.id.spinnerPhone)
        spinnerHeadset = findViewById(R.id.spinnerHeadset)
        btnPhone = findViewById(R.id.btnPhone)
        btnHeadset = findViewById(R.id.btnHeadset)
        btnPrepare = findViewById(R.id.btnPrepare)
        status = findViewById(R.id.status)
        logView = findViewById(R.id.log)
        logScroll = findViewById(R.id.logScroll)

        routes = AudioRoutes(getSystemService(AudioManager::class.java))
        listener = Listener(this, ::onHeard, { status.text = it }, ::log, { setTurn(null) })
        speaker = Speaker(this, { busy -> listener.muted = busy }, ::log)

        val prefs = getPreferences(MODE_PRIVATE)
        setupSpinner(spinnerPhone, prefs.getString(PREF_PHONE, Lang.ENGLISH.name)!!, PREF_PHONE)
        setupSpinner(spinnerHeadset, prefs.getString(PREF_HEADSET, Lang.SPANISH.name)!!, PREF_HEADSET)

        btnPhone.setOnClickListener { startTurn(Side.PHONE) }
        btnHeadset.setOnClickListener { startTurn(Side.HEADSET) }
        findViewById<Button>(R.id.btnStop).setOnClickListener { stopAll() }
        btnPrepare.setOnClickListener { prepare() }

        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_CONNECT), 1)
        showLastCrash()
        log(Listener.describeRecognizer(this))
        log(routes.describe())
        setTurn(null)
        updateButtons()
    }

    /**
     * Si la app se cerró por un fallo, guarda la traza y la enseña en el registro al volver a abrirla (así se puede
     * diagnosticar sin conectar el móvil al PC).
     */
    private fun showLastCrash() {
        val file = java.io.File(filesDir, CRASH_FILE)
        if (file.exists()) {
            log("La última vez la app se cerró por este fallo:\n" + file.readText().lines().take(15).joinToString("\n"))
            file.delete()
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { file.writeText(e.stackTraceToString()) }
            previous?.uncaughtException(thread, e)
        }
    }

    override fun onDestroy() {
        stopAll()
        speaker.shutdown()
        translators.close()
        super.onDestroy()
    }

    private fun setupSpinner(spinner: Spinner, saved: String, key: String) {
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Lang.entries)
        spinner.setSelection(Lang.entries.indexOfFirst { it.name == saved }.coerceAtLeast(0))
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                getPreferences(MODE_PRIVATE).edit().putString(key, Lang.entries[position].name).apply()
                updateButtons()
                // El turno en marcha usa los idiomas con los que empezó: se para para no mezclarlos
                if (turn != null) stopAll()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    /**
     * Un idioma está preparado cuando tiene reconocimiento de voz instalado, voz sintética sin conexión y modelo de
     * traducción. Se recuerda entre arranques: con los dos idiomas elegidos preparados, el botón Preparar desaparece.
     */
    private fun isPrepared(lang: Lang) = getPreferences(MODE_PRIVATE).getBoolean(PREF_PREPARED + lang.name, false)

    private fun setPrepared(lang: Lang, value: Boolean) =
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_PREPARED + lang.name, value).apply()

    private fun updateButtons() {
        btnPhone.text = getString(R.string.listen_phone, phoneLang.label)
        btnHeadset.text = getString(R.string.listen_headset, headsetLang.label)
        btnPrepare.visibility = if (isPrepared(phoneLang) && isPrepared(headsetLang)) View.GONE else View.VISIBLE
    }

    private fun prepare() {
        val pairs = listOf(phoneLang to headsetLang, headsetLang to phoneLang).distinct()
        val langs = pairs.map { it.first }.distinct()
        // Partes que faltan por confirmar de cada idioma: reconocedor, voz sintética y traducción desde ese idioma
        val pending = langs.associateWith { mutableSetOf("voz", "tts", "trad") }
        val failed = mutableSetOf<Lang>()

        fun report(lang: Lang, part: String, message: String, ok: Boolean) {
            log(message)
            if (ok) pending.getValue(lang).remove(part) else failed += lang
            if (pending.getValue(lang).isEmpty() && lang !in failed) {
                setPrepared(lang, true)
                updateButtons()
            }
        }

        log("Preparando idiomas (la primera vez necesita conexión)…")
        pairs.forEach { (from, to) ->
            translators.prepare(from, to) { msg, ok -> report(from, "trad", msg, ok) }
        }
        langs.forEach { lang ->
            Listener.ensureModel(this, lang) { msg, ok -> report(lang, "voz", msg, ok) }
            val (msg, ok) = speaker.checkVoice(lang)
            report(lang, "tts", msg, ok)
        }
    }

    private fun startTurn(side: Side) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            log("Falta el permiso de micrófono")
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_CONNECT), 1)
            return
        }
        if (!routesActive) {
            withHeadset = routes.activate()
            routesActive = true
            if (!withHeadset) log("No hay auriculares LE Audio conectados: modo prueba solo con el móvil")
            log(routes.describe())
        }
        speaker.stop()
        setTurn(side)
        try {
            when (side) {
                Side.PHONE -> listener.start(phoneLang, routes.phoneMic, fromHeadset = false)
                Side.HEADSET -> listener.start(
                    headsetLang,
                    if (withHeadset) routes.headsetMic else routes.phoneMic,
                    fromHeadset = withHeadset,
                )
            }
        } catch (e: Exception) {
            log("No se pudo empezar a escuchar: $e")
            stopAll()
        }
    }

    private fun stopAll() {
        listener.stop()
        speaker.stop()
        if (routesActive) routes.release()
        routesActive = false
        setTurn(null)
    }

    private fun onHeard(text: String) {
        val side = turn ?: return
        val (from, to) = if (side == Side.PHONE) phoneLang to headsetLang else headsetLang to phoneLang
        log("${from.label}: $text")
        status.text = ""
        translators.translate(text, from, to) { translated ->
            if (translated == null) {
                log("  ✗ no se pudo traducir: pulsa Preparar idiomas")
                setPrepared(from, false)
                updateButtons()
                return@translate
            }
            log("  → ${to.label}: $translated")
            if (side == Side.PHONE) {
                speaker.speak(translated, to, if (withHeadset) routes.headsetOut else routes.phoneSpeaker, withHeadset)
            } else {
                speaker.speak(translated, to, routes.phoneSpeaker, toHeadset = false)
            }
        }
    }

    private fun setTurn(side: Side?) {
        turn = side
        btnPhone.alpha = if (side == Side.PHONE) 1f else 0.6f
        btnHeadset.alpha = if (side == Side.HEADSET) 1f else 0.6f
        status.text = when (side) {
            Side.PHONE -> "Escuchando el móvil…"
            Side.HEADSET -> "Escuchando los auriculares…"
            null -> "Parado"
        }
        if (side != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun log(line: String) {
        runOnUiThread {
            logView.append(line + "\n")
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    companion object {
        private const val PREF_PHONE = "lang_phone"
        private const val PREF_HEADSET = "lang_headset"
        private const val CRASH_FILE = "ultimo_fallo.txt"
        private const val PREF_PREPARED = "prepared_"
    }
}
