package es.traductorenvivo.app

import android.content.Context
import android.content.Intent
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import com.google.mlkit.nl.translate.TranslateLanguage
import java.util.Locale

/**
 * Un idioma: su etiqueta BCP-47 con región (reconocedor y voz sintética, p. ej. `en-US`) y su código de ML Kit
 * (traducción, p. ej. `en`).
 */
data class Lang(val tag: String, val mlKit: String) {

    val locale: Locale get() = Locale.forLanguageTag(tag)

    /** Solo el idioma: «Inglés». */
    val label: String get() = locale.getDisplayLanguage(SPANISH).capitalized()

    /** Idioma y región: «Inglés (Estados Unidos)». */
    val fullLabel: String get() = locale.getDisplayName(SPANISH).capitalized()

    override fun toString() = label

    companion object {
        private val SPANISH = Locale.forLanguageTag("es-ES")

        const val DEFAULT_PHONE = "en-US"
        const val DEFAULT_HEADSET = "es-ES"
        val DEFAULT_ENABLED = setOf(DEFAULT_PHONE, DEFAULT_HEADSET)

        private fun String.capitalized() = replaceFirstChar { it.titlecase(SPANISH) }

        /** El idioma de [tag], o null si ML Kit no sabe traducirlo. */
        fun of(tag: String): Lang? =
            TranslateLanguage.fromLanguageTag(Locale.forLanguageTag(tag).language)?.let { Lang(tag, it) }
    }
}

/** Idiomas que se pueden usar: los que reconoce el reconocedor en el dispositivo y además traduce ML Kit. */
object Catalog {

    class Entry(val lang: Lang, val installed: Boolean)

    /** Por si el reconocedor no sabe decir qué idiomas admite (el reconocedor por defecto de algunos móviles). */
    private val FALLBACK = listOf(
        "en-US", "en-GB", "es-ES", "es-US", "fr-FR", "de-DE", "it-IT", "pt-PT", "pt-BR", "ca-ES", "nl-NL", "pl-PL",
        "ru-RU", "uk-UA", "ro-RO", "cs-CZ", "hu-HU", "el-GR", "sv-SE", "da-DK", "nb-NO", "fi-FI", "tr-TR", "ar-SA",
        "hi-IN", "ja-JP", "ko-KR", "zh-CN",
    )

    private fun fallback() = FALLBACK.mapNotNull(Lang::of).map { Entry(it, false) }.sortedBy { it.lang.fullLabel }

    /** Carga el catálogo; [done] se llama en el hilo principal. */
    fun load(context: Context, done: (List<Entry>) -> Unit) {
        val rec = Listener.createRecognizer(context) ?: return done(fallback())
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        rec.checkRecognitionSupport(intent, context.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) {
                rec.destroy()
                val installed = support.installedOnDeviceLanguages.toSet()
                val entries = (support.installedOnDeviceLanguages + support.pendingOnDeviceLanguages +
                    support.supportedOnDeviceLanguages)
                    .distinct()
                    .mapNotNull(Lang::of)
                    .map { Entry(it, it.tag in installed) }
                    .sortedBy { it.lang.fullLabel }
                done(entries.ifEmpty { fallback() })
            }

            override fun onError(error: Int) {
                rec.destroy()
                done(fallback())
            }
        })
    }
}
