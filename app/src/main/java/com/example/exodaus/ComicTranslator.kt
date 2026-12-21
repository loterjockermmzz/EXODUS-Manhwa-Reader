package com.example.exodaus

import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions

/** On-device-only translation. Models are downloaded by ML Kit only after translation is enabled. */
internal class ComicTranslator : AutoCloseable {
    private val languageIdentifier = LanguageIdentification.getClient()
    private var translator: Translator? = null
    private var translatorLanguage: String? = null

    fun translatePage(
        text: String,
        preferredLanguage: ReaderLanguage,
        callback: (Result<String>) -> Unit,
    ) {
        val sourceCode = preferredLanguage.translateCode
        if (preferredLanguage == ReaderLanguage.ENGLISH) {
            callback(Result.success(text))
            return
        }
        if (sourceCode != null) {
            translateWithCode(text, sourceCode, callback)
            return
        }
        languageIdentifier.identifyLanguage(text)
            .addOnSuccessListener { detected ->
                val code = if (detected == "und") null else detected
                if (code == null || code.startsWith("en")) callback(Result.success(text))
                else translateWithCode(text, code, callback)
            }
            .addOnFailureListener { callback(Result.failure(it)) }
    }

    private fun translateWithCode(
        text: String,
        languageTag: String,
        callback: (Result<String>) -> Unit,
    ) {
        val source = TranslateLanguage.fromLanguageTag(languageTag)
        if (source == null) {
            callback(Result.failure(IllegalArgumentException("Translation is not available for language '$languageTag'")))
            return
        }
        if (source == TranslateLanguage.ENGLISH) {
            callback(Result.success(text))
            return
        }
        val code = languageTag.lowercase()
        if (translatorLanguage != code) {
            translator?.close()
            translatorLanguage = code
            translator = Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(source)
                    .setTargetLanguage(TranslateLanguage.ENGLISH)
                    .build()
            )
        }
        val activeTranslator = translator ?: run {
            callback(Result.failure(IllegalStateException("Translator could not be initialized")))
            return
        }
        activeTranslator.downloadModelIfNeeded(DownloadConditions.Builder().requireWifi().build())
            .continueWithTask { activeTranslator.translate(text) }
            .addOnSuccessListener { callback(Result.success(it)) }
            .addOnFailureListener { callback(Result.failure(it)) }
    }

    override fun close() {
        translator?.close()
        translator = null
        translatorLanguage = null
        languageIdentifier.close()
    }
}
