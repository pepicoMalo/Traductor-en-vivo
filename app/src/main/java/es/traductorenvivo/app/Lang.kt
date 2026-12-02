package es.traductorenvivo.app

import com.google.mlkit.nl.translate.TranslateLanguage
import java.util.Locale

/**
 * Idiomas disponibles. Para añadir uno: una entrada más con su etiqueta BCP-47 (reconocedor y voz) y su código de
 * ML Kit (traducción).
 */
enum class Lang(val tag: String, val mlKit: String, val label: String) {
    ENGLISH("en-US", TranslateLanguage.ENGLISH, "Inglés"),
    SPANISH("es-ES", TranslateLanguage.SPANISH, "Español");

    val locale: Locale get() = Locale.forLanguageTag(tag)

    override fun toString() = label
}
