package es.traductorenvivo.app

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions

/** Traducción sin conexión con ML Kit. Los modelos (~30 MB por idioma) se bajan una vez con [prepare]. */
class Translators {
    private val clients = mutableMapOf<Pair<Lang, Lang>, Translator>()

    private fun client(from: Lang, to: Lang) = clients.getOrPut(from to to) {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(from.mlKit)
                .setTargetLanguage(to.mlKit)
                .build()
        )
    }

    /** [done] recibe el texto para el registro y si el modelo quedó listo. */
    fun prepare(from: Lang, to: Lang, done: (String, Boolean) -> Unit) {
        client(from, to).downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener { done("Traducción ${from.label} → ${to.label}: lista", true) }
            .addOnFailureListener { done("Traducción ${from.label} → ${to.label}: error (${it.message})", false) }
    }

    fun translate(text: String, from: Lang, to: Lang, done: (String?) -> Unit) {
        if (from == to) {
            done(text)
            return
        }
        client(from, to).translate(text)
            .addOnSuccessListener { done(it) }
            .addOnFailureListener { done(null) }
    }

    fun close() {
        clients.values.forEach { it.close() }
        clients.clear()
    }
}
