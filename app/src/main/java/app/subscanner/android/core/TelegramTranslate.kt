package app.subscanner.android.core

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Offline post translation (1.5.2, Armin: optional, in Telegram
 * settings, default OFF, never forced).
 *
 * ML Kit on-device translate FA<->EN. The language packs (~30 MB
 * each) download ONLY when the user turns the feature on in Telegram
 * settings; after that every translation runs on-device with zero
 * network. Source language is auto-detected by script (Persian/
 * Arabic script vs Latin), which is exact for the FA<->EN pair and
 * avoids bundling a language-id model.
 */
object TelegramTranslate {

    /** Pack lifecycle surfaced in Telegram settings. */
    enum class PackState { OFF, DOWNLOADING, READY, ERROR }

    private val translators = ConcurrentHashMap<String, Translator>()

    /** True when [text] is predominantly Persian/Arabic script. */
    fun isPersianText(text: String): Boolean {
        var fa = 0
        var latin = 0
        for (ch in text) {
            when (ch) {
                in '\u0600'..'\u06FF', in '\uFB50'..'\uFDFF',
                in '\uFE70'..'\uFEFF',
                -> fa++
                in 'a'..'z', in 'A'..'Z' -> latin++
            }
        }
        return fa > 0 && fa >= latin
    }

    /** (source, target) ML Kit language codes for [text]: FA->EN or EN->FA. */
    fun directionFor(text: String): Pair<String, String> =
        if (isPersianText(text)) {
            TranslateLanguage.PERSIAN to TranslateLanguage.ENGLISH
        } else {
            TranslateLanguage.ENGLISH to TranslateLanguage.PERSIAN
        }

    private fun translator(source: String, target: String): Translator =
        translators.getOrPut("$source->$target") {
            Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(source)
                    .setTargetLanguage(target)
                    .build(),
            )
        }

    /** Languages whose packs this feature manages. */
    private val packLanguages = listOf(
        TranslateLanguage.PERSIAN,
        TranslateLanguage.ENGLISH,
    )

    /** True when both FA and EN packs are already on the device. */
    suspend fun packsDownloaded(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val downloaded = Tasks.await(
                RemoteModelManager.getInstance()
                    .getDownloadedModels(TranslateRemoteModel::class.java),
            ).map { it.language }.toSet()
            packLanguages.all { it in downloaded }
        }.getOrDefault(false)
    }

    /**
     * Downloads both packs (user explicitly enabled the feature).
     * ML Kit reports no byte progress for translate packs, so the UI
     * shows an indeterminate state. Returns true when both are ready.
     */
    suspend fun downloadPacks(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val conditions = DownloadConditions.Builder().build()
            for ((source, target) in listOf(
                TranslateLanguage.PERSIAN to TranslateLanguage.ENGLISH,
                TranslateLanguage.ENGLISH to TranslateLanguage.PERSIAN,
            )) {
                Tasks.await(
                    translator(source, target).downloadModelIfNeeded(conditions),
                )
            }
            packsDownloaded()
        }.getOrDefault(false)
    }

    /** Deletes both packs from the device. */
    suspend fun deletePacks(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val manager = RemoteModelManager.getInstance()
            for (language in packLanguages) {
                Tasks.await(
                    manager.deleteDownloadedModel(
                        TranslateRemoteModel.Builder(language).build(),
                    ),
                )
            }
            true
        }.getOrDefault(false)
    }

    /**
     * Translates [text] on-device. Null on failure (packs missing,
     * empty input). Never touches the network: models must already
     * be downloaded, which the settings flow guarantees.
     */
    suspend fun translate(text: String): String? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val (source, target) = directionFor(clean)
                Tasks.await(translator(source, target).translate(clean))
                    .takeIf { it.isNotBlank() }
            }.getOrNull()
        }
    }
}
