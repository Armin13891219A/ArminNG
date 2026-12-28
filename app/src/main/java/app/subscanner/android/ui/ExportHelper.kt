package app.subscanner.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.subscanner.android.core.CountryGroup
import app.subscanner.android.core.ResultsExporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

object ExportHelper {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun copyText(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun readClipboardText(context: Context): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return ""
        val clip = cm.primaryClip ?: return ""
        if (clip.itemCount == 0) return ""
        return clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
    }

    fun shareTxtFile(context: Context, fileName: String, content: String, chooserTitle: String) {
        val appCtx = context.applicationContext
        ioScope.launch {
            val uri = runCatching {
                val exportsDir = File(appCtx.filesDir, "exports").apply { mkdirs() }
                val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val target = File(exportsDir, safeName)
                val tmp = File(exportsDir, "$safeName.tmp")
                tmp.writeText(content, Charsets.UTF_8)
                if (!tmp.renameTo(target)) {
                    target.writeText(content, Charsets.UTF_8)
                    tmp.delete()
                }
                FileProvider.getUriForFile(
                    appCtx,
                    "${appCtx.packageName}.fileprovider",
                    target,
                )
            }.getOrNull() ?: return@launch

            withContext(Dispatchers.Main) {
                runCatching {
                    val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_TITLE, safeName)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val chooser = Intent.createChooser(intent, chooserTitle).apply {
                        if (context !is android.app.Activity) {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                    context.startActivity(chooser)
                }
            }
        }
    }

    fun formatAll(groups: List<CountryGroup>): String = ResultsExporter.formatCombined(groups)
    fun formatCountry(group: CountryGroup): String = ResultsExporter.formatCountry(group)
}