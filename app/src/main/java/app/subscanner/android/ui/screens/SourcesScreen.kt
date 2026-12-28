package app.subscanner.android.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.subscanner.android.core.AppLanguage
import app.subscanner.android.core.ScanUiState
import app.subscanner.android.core.SubFetcher
import app.subscanner.android.ui.ExportHelper
import app.subscanner.android.ui.components.AviationChip
import app.subscanner.android.ui.components.FileTxtIcon
import app.subscanner.android.ui.components.MachinedCard
import app.subscanner.android.ui.components.PrimaryPillButton
import app.subscanner.android.ui.components.TrashIcon
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.VazirmatnFontFamily

@Composable
fun SourcesScreen(
    state: ScanUiState,
    onUpdateLinks: (String) -> Unit,
    onImportTxt: () -> Unit,
    onRemoveImportedFile: (String) -> Unit,
    onScanNow: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val context = LocalContext.current
    val isFa = state.settings.language == AppLanguage.FA

    var draftUrl by rememberSaveable { mutableStateOf("") }
    var rawEditorOpen by rememberSaveable { mutableStateOf(false) }

    val lines = remember(state.linksText) {
        state.linksText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 124.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column {
                Text(
                    text = s.sourcesTitle,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = s.sourcesSubtitle,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkSecondary,
                    fontSize = 13.sp,
                )
            }
        }

        item {
            MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.consoleBg)
                            .padding(horizontal = 13.dp, vertical = 13.dp),
                    ) {
                        if (draftUrl.isEmpty()) {
                            Text(
                                text = s.addSourcePlaceholder,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkMuted,
                                fontSize = 13.sp,
                            )
                        }
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            BasicTextField(
                                value = draftUrl,
                                onValueChange = { draftUrl = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = c.inkPrimary,
                                    fontSize = 12.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                ),
                                cursorBrush = SolidColor(c.accent),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            modifier = Modifier
                                .height(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    val pasted = ExportHelper.readClipboardText(context).trim()
                                    if (pasted.isNotEmpty()) draftUrl = pasted
                                },
                            shape = RoundedCornerShape(10.dp),
                            color = c.surfaceElevated,
                            border = BorderStroke(1.dp, c.hairline),
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 16.dp)) {
                                Text(
                                    s.pasteClipboard,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    val rawLines = draftUrl.lines().map { it.trim() }.filter { it.isNotEmpty() }
                                    if (rawLines.isEmpty()) return@clickable
                                    val valid = rawLines.filter { SubFetcher.isSafePublicHttpUrl(it) }
                                    if (valid.isEmpty()) {
                                        Toast.makeText(
                                            context,
                                            if (isFa) "لینک معتبر http/https عمومی وارد کنید" else "Enter a valid public http(s) URL",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                        return@clickable
                                    }
                                    val appended = (lines + valid).distinct().joinToString("\n")
                                    onUpdateLinks(appended)
                                    draftUrl = ""
                                    if (valid.size < rawLines.size) {
                                        Toast.makeText(
                                            context,
                                            if (isFa) "${valid.size} لینک معتبر اضافه شد" else "Added ${valid.size} valid URL(s)",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                },
                            shape = RoundedCornerShape(10.dp),
                            color = c.accent,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    s.add,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.accentInk,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onImportTxt),
                        shape = RoundedCornerShape(10.dp),
                        color = c.surfaceElevated,
                        border = BorderStroke(1.dp, c.hairline),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            FileTxtIcon(color = c.accent, size = 16.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = s.importTxt,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        if (state.importedFiles.isNotEmpty()) {
            item {
                Text(
                    text = s.importedFilesLabel,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            itemsIndexed(state.importedFiles, key = { _, f -> "txt:${f.id}" }) { _, file ->
                MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 14.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 13.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AviationChip(text = "TXT", highlighted = true)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = file.fileName,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = s.txtConfigsCount(file.configCount),
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkMuted,
                                fontSize = 11.sp,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onRemoveImportedFile(file.id) }
                                .padding(6.dp),
                        ) {
                            TrashIcon(color = c.inkMuted, size = 16.dp)
                        }
                    }
                }
            }
        }

        itemsIndexed(lines, key = { idx, url -> "$idx:$url" }) { index, url ->
            val isRepo = SubFetcher.parseGitHubRepoRef(url) != null
            val isBase64Hint = url.contains("sub", ignoreCase = true)
            val badge = when {
                isRepo -> "REPO"
                isBase64Hint -> "SUB"
                else -> "RAW"
            }

            MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 14.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 13.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AviationChip(text = badge, highlighted = isRepo)
                    Spacer(Modifier.width(10.dp))
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = url.removePrefix("https://").removePrefix("http://"),
                            color = c.inkPrimary,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                val next = lines.toMutableList().apply { removeAt(index) }
                                onUpdateLinks(next.joinToString("\n"))
                            }
                            .padding(6.dp),
                    ) {
                        TrashIcon(color = c.inkMuted, size = 16.dp)
                    }
                }
            }
        }

        item {
            MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 14.dp) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { rawEditorOpen = !rawEditorOpen }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val editorLabel = if (isFa) {
                            if (rawEditorOpen) "ویرایشگر خام ▾" else "ویرایشگر خام ▸"
                        } else {
                            if (rawEditorOpen) "RAW EDITOR ▾" else "RAW EDITOR ▸"
                        }
                        Text(
                            text = editorLabel,
                            color = c.inkSecondary,
                            fontSize = 11.5.sp,
                            fontFamily = if (isFa) VazirmatnFontFamily else FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = if (isFa) 0.sp else 0.7.sp,
                        )
                        Text(
                            text = "${lines.size}",
                            color = c.accent,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    if (rawEditorOpen) {
                        Spacer(Modifier.height(10.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(c.consoleBg)
                                .padding(12.dp),
                        ) {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                BasicTextField(
                                    value = state.linksText,
                                    onValueChange = onUpdateLinks,
                                    textStyle = TextStyle(
                                        color = c.inkPrimary,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        lineHeight = 18.sp,
                                    ),
                                    cursorBrush = SolidColor(c.accent),
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            PrimaryPillButton(
                text = s.scanNow,
                onClick = onScanNow,
                containerColor = c.accent,
                contentColor = c.accentInk,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}