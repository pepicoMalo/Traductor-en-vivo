package es.traductorenvivo.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.AudioManager
import android.media.audiofx.AcousticEchoCanceler
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView

/**
 * Pantalla única: arriba el apartado del móvil, abajo el de los auriculares, cada uno con su idioma y su botón. Un
 * toque en «Habla el móvil» o «Hablan los auriculares» fija el turno, que se mantiene (frase tras frase) hasta tocar el
 * otro botón o Parar.
 *
 * - Turno móvil: micro del móvil → idioma de arriba → traducción → auriculares.
 * - Turno auriculares: micro de los auriculares → idioma de abajo → traducción → altavoz del móvil.
 *
 * Sin auriculares LE Audio conectados funciona solo con el móvil (micro y altavoz del móvil en los dos turnos). Con el
 * sonido silenciado no se lee nada en voz alta: la traducción sale escrita en letra grande.
 */
class MainActivity : Activity() {

    private enum class Side { PHONE, HEADSET }

    private lateinit var spinnerPhone: Spinner
    private lateinit var spinnerHeadset: Spinner
    private lateinit var btnPhone: Button
    private lateinit var btnHeadset: Button
    private lateinit var btnPrepare: Button
    private lateinit var btnLangs: Button
    private lateinit var btnMute: Button
    private lateinit var status: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var bigText: TextView
    private lateinit var bigScroll: ScrollView

    private lateinit var routes: AudioRoutes
    private lateinit var listener: Listener
    private lateinit var speaker: Speaker
    private val translators = Translators()

    private var turn: Side? = null
    private var routesActive = false
    private var withHeadset = false
    private var muted = false

    /** Idiomas que salen en los selectores, en el orden del catálogo. */
    private var enabled: List<Lang> = emptyList()

    private val prefs get() = getPreferences(MODE_PRIVATE)
    private val phoneLang get() = enabled[spinnerPhone.selectedItemPosition.coerceAtLeast(0)]
    private val headsetLang get() = enabled[spinnerHeadset.selectedItemPosition.coerceAtLeast(0)]

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        spinnerPhone = findViewById(R.id.spinnerPhone)
        spinnerHeadset = findViewById(R.id.spinnerHeadset)
        btnPhone = findViewById(R.id.btnPhone)
        btnHeadset = findViewById(R.id.btnHeadset)
        btnPrepare = findViewById(R.id.btnPrepare)
        btnLangs = findViewById(R.id.btnLangs)
        btnMute = findViewById(R.id.btnMute)
        status = findViewById(R.id.status)
        logView = findViewById(R.id.log)
        logScroll = findViewById(R.id.logScroll)
        bigText = findViewById(R.id.bigText)
        bigScroll = findViewById(R.id.bigScroll)

        routes = AudioRoutes(getSystemService(AudioManager::class.java))
        listener = Listener(this, ::onHeard, ::onPartial, ::log, { setTurn(null) })
        // El micro solo se silencia mientras habla la voz si el eco es inevitable: micro y altavoz del mismo móvil y
        // sin cancelador de eco. Si no, sigue escuchando para no perder nada de lo que se dice.
        speaker = Speaker(this, { busy ->
            listener.muted = busy && !withHeadset && !AcousticEchoCanceler.isAvailable()
        }, ::log)

        loadEnabled()
        setupSpinners()

        btnPhone.setOnClickListener { startTurn(Side.PHONE) }
        btnHeadset.setOnClickListener { startTurn(Side.HEADSET) }
        findViewById<Button>(R.id.btnStop).setOnClickListener { stopAll() }
        btnPrepare.setOnClickListener { prepare(listOf(phoneLang, headsetLang).distinct().filterNot(::isPrepared)) }
        btnLangs.setOnClickListener { chooseLanguages() }
        btnMute.setOnClickListener { setMuted(!muted) }

        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_CONNECT), 1)
        showLastCrash()
        log(Listener.describeRecognizer(this))
        log(routes.describe())
        setTurn(null)
        setMuted(prefs.getBoolean(PREF_MUTED, false))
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

    // ---- Idiomas ----

    private fun loadEnabled() {
        val tags = prefs.getStringSet(PREF_ENABLED, null) ?: Lang.DEFAULT_ENABLED
        enabled = tags.mapNotNull(Lang::of).sortedBy { it.fullLabel }.ifEmpty { Lang.DEFAULT_ENABLED.mapNotNull(Lang::of) }
    }

    /** Nombre en selectores y botones: solo el idioma, salvo que haya dos variantes del mismo (inglés de EE. UU. y RU). */
    private fun nameOf(lang: Lang) =
        if (enabled.count { it.locale.language == lang.locale.language } > 1) lang.fullLabel else lang.label

    private fun setupSpinners() {
        val names = enabled.map(::nameOf)
        setupSpinner(spinnerPhone, names, prefs.getString(PREF_PHONE, null) ?: Lang.DEFAULT_PHONE, PREF_PHONE)
        setupSpinner(spinnerHeadset, names, prefs.getString(PREF_HEADSET, null) ?: Lang.DEFAULT_HEADSET, PREF_HEADSET)
        updateButtons()
    }

    private fun setupSpinner(spinner: Spinner, names: List<String>, saved: String, key: String) {
        spinner.onItemSelectedListener = null
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        spinner.setSelection(enabled.indexOfFirst { it.tag == saved }.coerceAtLeast(0), false)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.edit().putString(key, enabled[position].tag).apply()
                updateButtons()
                // El turno en marcha usa los idiomas con los que empezó: se para para no mezclarlos
                if (turn != null) stopAll()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    /** Lista de todos los idiomas posibles para marcar los que salen en los selectores; los nuevos se preparan. */
    private fun chooseLanguages() {
        log("Buscando idiomas disponibles…")
        Catalog.load(this) { catalog ->
            if (isFinishing) return@load
            val current = enabled.map { it.tag }.toSet()
            val checked = BooleanArray(catalog.size) { catalog[it].lang.tag in current }
            val labels = catalog.map { if (it.installed) "${it.lang.fullLabel}  ✓" else it.lang.fullLabel }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Idiomas (✓ = reconocimiento ya instalado)")
                .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Aceptar") { _, _ ->
                    val chosen = catalog.filterIndexed { i, _ -> checked[i] }.map { it.lang }
                    if (chosen.isEmpty()) {
                        log("Hay que dejar al menos un idioma")
                        return@setPositiveButton
                    }
                    if (turn != null) stopAll()
                    prefs.edit().putStringSet(PREF_ENABLED, chosen.map { it.tag }.toSet()).apply()
                    loadEnabled()
                    setupSpinners()
                    val added = chosen.filter { it.tag !in current && !isPrepared(it) }
                    if (added.isNotEmpty()) prepare(added)
                }
                .show()
        }
    }

    /**
     * Un idioma está preparado cuando tiene el reconocimiento de voz instalado y el modelo de traducción. La voz
     * sintética sin conexión no es obligatoria: sin ella se puede usar con el sonido silenciado. Se recuerda entre
     * arranques: con los dos idiomas elegidos preparados, Preparar idiomas deja su sitio a Añadir idiomas.
     */
    private fun isPrepared(lang: Lang) = prefs.getBoolean(PREF_PREPARED + lang.tag, false)

    private fun setPrepared(lang: Lang, value: Boolean) = prefs.edit().putBoolean(PREF_PREPARED + lang.tag, value).apply()

    private fun updateButtons() {
        if (enabled.isEmpty()) return
        btnPhone.text = getString(R.string.listen_phone, nameOf(phoneLang))
        btnHeadset.text = getString(R.string.listen_headset, nameOf(headsetLang))
        val ready = isPrepared(phoneLang) && isPrepared(headsetLang)
        btnPrepare.visibility = if (ready) View.GONE else View.VISIBLE
        btnLangs.visibility = if (ready) View.VISIBLE else View.GONE
    }

    private fun prepare(langs: List<Lang>) {
        if (langs.isEmpty()) return
        val pending = langs.associateWith { mutableSetOf("voz", "trad") }
        val failed = mutableSetOf<Lang>()

        fun report(lang: Lang, part: String, message: String, ok: Boolean) {
            log(message)
            if (ok) pending.getValue(lang).remove(part) else failed += lang
            if (pending.getValue(lang).isEmpty() && lang !in failed) {
                setPrepared(lang, true)
                updateButtons()
            }
        }

        log("Preparando ${langs.joinToString { it.fullLabel }} (la primera vez necesita conexión)…")
        langs.forEach { lang ->
            translators.prepare(lang) { msg, ok -> report(lang, "trad", msg, ok) }
            Listener.ensureModel(this, lang) { msg, ok -> report(lang, "voz", msg, ok) }
            val (msg, ok) = speaker.checkVoice(lang)
            log(if (ok) msg else "$msg (se puede usar con el sonido silenciado)")
        }
    }

    // ---- Turnos ----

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
                Side.PHONE -> listener.start(
                    phoneLang, routes.phoneMic, fromHeadset = false, echoCancel = !withHeadset,
                )
                Side.HEADSET -> listener.start(
                    headsetLang,
                    if (withHeadset) routes.headsetMic else routes.phoneMic,
                    fromHeadset = withHeadset,
                    echoCancel = !withHeadset,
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
                setPrepared(to, false)
                updateButtons()
                return@translate
            }
            log("  → ${to.label}: $translated")
            showBig(text, translated)
            when {
                muted -> {}
                side == Side.PHONE ->
                    speaker.speak(translated, to, if (withHeadset) routes.headsetOut else routes.phoneSpeaker, voiceComm = true)
                // Con auriculares, el altavoz del móvil va como multimedia (en modo llamada iría a los auriculares);
                // sin ellos, como llamada para que el cancelador de eco lo quite del micro
                else -> speaker.speak(translated, to, routes.phoneSpeaker, voiceComm = !withHeadset)
            }
        }
    }

    private fun onPartial(text: String) {
        val delay = listener.backlogSeconds
        status.text = if (delay >= 2f) "$text  (retraso ${delay.toInt()} s)" else text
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

    // ---- Silencio y texto grande ----

    private fun setMuted(value: Boolean) {
        muted = value
        prefs.edit().putBoolean(PREF_MUTED, value).apply()
        if (value) speaker.stop()
        btnMute.text = getString(if (value) R.string.unmute else R.string.mute)
        logScroll.visibility = if (value) View.GONE else View.VISIBLE
        bigScroll.visibility = if (value) View.VISIBLE else View.GONE
    }

    /** Añade al texto grande lo reconocido (pequeño) y la traducción (grande y en negrita). */
    private fun showBig(original: String, translated: String) {
        val sb = SpannableStringBuilder()
        if (bigText.length() > 0) sb.append("\n")
        sb.append(original).append("\n")
        val start = sb.length
        sb.append(translated).append("\n")
        sb.setSpan(RelativeSizeSpan(BIG_SCALE), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        bigText.append(sb)
        bigScroll.post { bigScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun log(line: String) {
        runOnUiThread {
            logView.append(line + "\n")
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    companion object {
        private const val PREF_PHONE = "lang_phone_tag"
        private const val PREF_HEADSET = "lang_headset_tag"
        private const val PREF_ENABLED = "langs_enabled"
        private const val PREF_PREPARED = "prepared_tag_"
        private const val PREF_MUTED = "muted"
        private const val CRASH_FILE = "ultimo_fallo.txt"

        /** Traducción a 16sp × 2 = 32sp. */
        private const val BIG_SCALE = 2f
    }
}
