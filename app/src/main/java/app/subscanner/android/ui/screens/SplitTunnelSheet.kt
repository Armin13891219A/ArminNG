package app.subscanner.android.ui.screens

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import app.subscanner.android.ui.components.MachinedCard
import app.subscanner.android.ui.components.PrimaryPillButton
import app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator
import app.subscanner.android.ui.theme.LocalReducedMotion
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.VazirmatnFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class LaunchableApp(
    val packageName: String,
    val label: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SplitTunnelSheet(
    mode: app.subscanner.android.core.SplitTunnelMode,
    onChangeMode: (app.subscanner.android.core.SplitTunnelMode) -> Unit,
    selectedPackages: Set<String>,
    onTogglePackage: (String) -> Unit,
    onClearAll: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val isFa = LocalLayoutDirection.current == LayoutDirection.Rtl
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current
    var closing by remember { mutableStateOf(false) }
    fun closeAnimated() {
        if (closing) return
        closing = true
        if (reducedMotion) onDismiss()
        else scope.launch { try { sheetState.hide() } finally { onDismiss() } }
    }
    var loaded by remember { mutableStateOf(false) }

    var apps by remember { mutableStateOf<List<LaunchableApp>>(emptyList()) }
    var query by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        val loadedApps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            }
            resolved
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .distinctBy { it.first }
                .filter { it.first != context.packageName }
                .sortedBy { it.second.lowercase() }
                .map { LaunchableApp(it.first, it.second) }
        }
        apps = loadedApps
        loaded = true
    }

    val filtered = remember(apps, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) apps
        else apps.filter { it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.sheetSurface,
        contentColor = c.inkPrimary,
        scrimColor = androidx.compose.ui.graphics.Color.Black.copy(alpha = if (c.isDark) 0.68f else 0.44f),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = s.splitTunnelTitle,
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    AnimatedContent(
                        targetState = mode to selectedPackages.size,
                        transitionSpec = { fadeIn(tween(if (reducedMotion) 0 else 180)) togetherWith fadeOut(tween(if (reducedMotion) 0 else 140)) },
                        label = "splitModeDesc",
                    ) { (currentMode, count) ->
                        Text(
                            text = if (currentMode == app.subscanner.android.core.SplitTunnelMode.ALLOW_ONLY) {
                                s.splitTunnelAllowDesc(count)
                            } else {
                                s.splitTunnelDesc(count)
                            },
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkMuted,
                            fontSize = 12.sp,
                        )
                    }
                }
                if (selectedPackages.isNotEmpty()) {
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .clickable(onClick = onClearAll),
                        shape = RoundedCornerShape(99.dp),
                        color = c.surfaceElevated,
                    ) {
                        Text(
                            text = s.clearAll,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            fontFamily = VazirmatnFontFamily,
                            color = c.accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            app.subscanner.android.ui.components.SlidingGlassSegmentedControl(
                options = listOf(
                    app.subscanner.android.core.SplitTunnelMode.BYPASS to s.splitModeBypass,
                    app.subscanner.android.core.SplitTunnelMode.ALLOW_ONLY to s.splitModeAllowOnly,
                ),
                selected = mode,
                onSelect = onChangeMode,
                modifier = Modifier.fillMaxWidth(),
                height = 42.dp,
                fontSize = 12.sp,
                useLiveBackdrop = false,
                accentActiveBorder = c.accent.copy(alpha = 0.55f),
            )

            MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 12.dp) {
                Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                    if (query.isEmpty()) {
                        Text(
                            text = s.searchApps,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkMuted,
                            fontSize = 13.sp,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkPrimary,
                            fontSize = 13.sp,
                        ),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))

            if (!loaded) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(340.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        WavyIndeterminateProgressIndicator(
                            color = c.accent,
                            trackColor = c.surfaceElevated,
                            strokeWidth = 3.4.dp,
                            wavelength = 24.dp,
                            amplitude = 2.4.dp,
                            modifier = Modifier.padding(horizontal = 48.dp),
                        )
                    }
                }
            } else if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(340.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isFa) "برنامه‌ای با این نام پیدا نشد" else "No matching apps found",
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkMuted,
                        fontSize = 13.sp,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(filtered, key = { it.packageName }) { app ->
                        val checked = app.packageName in selectedPackages
                        val rowBg by animateColorAsState(
                            targetValue = if (checked) c.accentContainer else c.surfaceElevated,
                            animationSpec = tween(200, easing = FastOutSlowInEasing),
                            label = "splitRowBg",
                        )
                        Row(
                            modifier = Modifier
                                .animateItem(fadeInSpec = tween(180), placementSpec = spring(dampingRatio = 0.9f, stiffness = 350f), fadeOutSpec = tween(140))
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(rowBg)
                                .clickable { onTogglePackage(app.packageName) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = app.label,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = app.packageName,
                                    color = c.inkMuted,
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { onTogglePackage(app.packageName) },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = c.accent,
                                    checkmarkColor = c.accentInk,
                                    uncheckedColor = c.inkMuted,
                                ),
                            )
                        }
                    }
                }
            }

            PrimaryPillButton(
                text = s.doneLabel,
                onClick = { closeAnimated() },
                containerColor = c.accent,
                contentColor = c.accentInk,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}