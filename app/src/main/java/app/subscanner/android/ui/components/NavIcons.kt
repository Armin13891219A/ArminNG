package app.subscanner.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Minimalist 1.7dp monoline icons matching Linear's understated icon bar (1379141033). */
@Composable
fun ReticleIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 22.dp, filled: Boolean = false) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val c = Offset(w / 2f, w / 2f)
        val stroke = Stroke(width = w * 0.085f, cap = StrokeCap.Round)
        drawCircle(color = color, radius = w * 0.30f, center = c, style = stroke)
        if (filled) {
            drawCircle(color = color, radius = w * 0.11f, center = c)
        } else {
            drawCircle(color = color, radius = w * 0.06f, center = c)
        }
        drawLine(color, Offset(w / 2f, w * 0.08f), Offset(w / 2f, w * 0.21f), stroke.width, StrokeCap.Round)
        drawLine(color, Offset(w / 2f, w * 0.79f), Offset(w / 2f, w * 0.92f), stroke.width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.08f, w / 2f), Offset(w * 0.21f, w / 2f), stroke.width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.79f, w / 2f), Offset(w * 0.92f, w / 2f), stroke.width, StrokeCap.Round)
    }
}

@Composable
fun LinkIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val sw = w * 0.085f
        val st = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p1 = Path().apply {
            moveTo(w * 0.42f, w * 0.34f)
            lineTo(w * 0.30f, w * 0.34f)
            cubicTo(w * 0.14f, w * 0.34f, w * 0.14f, w * 0.66f, w * 0.30f, w * 0.66f)
            lineTo(w * 0.42f, w * 0.66f)
        }
        val p2 = Path().apply {
            moveTo(w * 0.58f, w * 0.34f)
            lineTo(w * 0.70f, w * 0.34f)
            cubicTo(w * 0.86f, w * 0.34f, w * 0.86f, w * 0.66f, w * 0.70f, w * 0.66f)
            lineTo(w * 0.58f, w * 0.66f)
        }
        drawPath(p1, color, style = st)
        drawPath(p2, color, style = st)
        drawLine(color, Offset(w * 0.36f, w * 0.50f), Offset(w * 0.64f, w * 0.50f), sw, StrokeCap.Round)
    }
}

@Composable
fun GlobeIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val c = Offset(w / 2f, w / 2f)
        val st = Stroke(width = w * 0.085f, cap = StrokeCap.Round)
        drawCircle(color, radius = w * 0.37f, center = c, style = st)
        drawOval(
            color = color,
            topLeft = Offset(w * 0.33f, w * 0.13f),
            size = Size(w * 0.34f, w * 0.74f),
            style = st,
        )
        drawLine(color, Offset(w * 0.14f, w * 0.50f), Offset(w * 0.86f, w * 0.50f), st.width, StrokeCap.Round)
    }
}

@Composable
fun TerminalIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.13f, w * 0.19f),
            size = Size(w * 0.74f, w * 0.62f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
            style = st,
        )
        val chev = Path().apply {
            moveTo(w * 0.29f, w * 0.39f)
            lineTo(w * 0.43f, w * 0.50f)
            lineTo(w * 0.29f, w * 0.61f)
        }
        drawPath(chev, color, style = st)
        drawLine(color, Offset(w * 0.52f, w * 0.61f), Offset(w * 0.70f, w * 0.61f), st.width, StrokeCap.Round)
    }
}

@Composable
fun SlidersIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val sw = w * 0.085f
        val st = Stroke(width = sw, cap = StrokeCap.Round)
        // Row 1
        drawLine(color, Offset(w * 0.14f, w * 0.30f), Offset(w * 0.34f, w * 0.30f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.54f, w * 0.30f), Offset(w * 0.86f, w * 0.30f), sw, StrokeCap.Round)
        drawCircle(color, radius = w * 0.09f, center = Offset(w * 0.44f, w * 0.30f), style = st)
        // Row 2
        drawLine(color, Offset(w * 0.14f, w * 0.70f), Offset(w * 0.52f, w * 0.70f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.72f, w * 0.70f), Offset(w * 0.86f, w * 0.70f), sw, StrokeCap.Round)
        drawCircle(color, radius = w * 0.09f, center = Offset(w * 0.62f, w * 0.70f), style = st)
    }
}

@Composable
fun CopyIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.34f, w * 0.34f),
            size = Size(w * 0.52f, w * 0.52f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
            style = st,
        )
        val back = Path().apply {
            moveTo(w * 0.66f, w * 0.28f)
            lineTo(w * 0.66f, w * 0.22f)
            cubicTo(w * 0.66f, w * 0.16f, w * 0.62f, w * 0.14f, w * 0.56f, w * 0.14f)
            lineTo(w * 0.22f, w * 0.14f)
            cubicTo(w * 0.16f, w * 0.14f, w * 0.14f, w * 0.18f, w * 0.14f, w * 0.24f)
            lineTo(w * 0.14f, w * 0.58f)
            cubicTo(w * 0.14f, w * 0.64f, w * 0.18f, w * 0.66f, w * 0.24f, w * 0.66f)
            lineTo(w * 0.28f, w * 0.66f)
        }
        drawPath(back, color, style = st)
    }
}

@Composable
fun ShareIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(color, Offset(w * 0.50f, w * 0.16f), Offset(w * 0.50f, w * 0.60f), st.width, StrokeCap.Round)
        val arr = Path().apply {
            moveTo(w * 0.34f, w * 0.32f)
            lineTo(w * 0.50f, w * 0.16f)
            lineTo(w * 0.66f, w * 0.32f)
        }
        drawPath(arr, color, style = st)
        val tray = Path().apply {
            moveTo(w * 0.20f, w * 0.56f)
            lineTo(w * 0.20f, w * 0.78f)
            cubicTo(w * 0.20f, w * 0.84f, w * 0.24f, w * 0.86f, w * 0.30f, w * 0.86f)
            lineTo(w * 0.70f, w * 0.86f)
            cubicTo(w * 0.76f, w * 0.86f, w * 0.80f, w * 0.84f, w * 0.80f, w * 0.78f)
            lineTo(w * 0.80f, w * 0.56f)
        }
        drawPath(tray, color, style = st)
    }
}

@Composable
fun TrashIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(color, Offset(w * 0.18f, w * 0.26f), Offset(w * 0.82f, w * 0.26f), st.width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.38f, w * 0.15f), Offset(w * 0.62f, w * 0.15f), st.width, StrokeCap.Round)
        val bin = Path().apply {
            moveTo(w * 0.26f, w * 0.26f)
            lineTo(w * 0.30f, w * 0.80f)
            cubicTo(w * 0.31f, w * 0.85f, w * 0.34f, w * 0.87f, w * 0.39f, w * 0.87f)
            lineTo(w * 0.61f, w * 0.87f)
            cubicTo(w * 0.66f, w * 0.87f, w * 0.69f, w * 0.85f, w * 0.70f, w * 0.80f)
            lineTo(w * 0.74f, w * 0.26f)
        }
        drawPath(bin, color, style = st)
    }
}

@Composable
fun TrayEmptyGraphic(color: Color, modifier: Modifier = Modifier, size: Dp = 74.dp) {
    // Inspired by Linear Inbox wireframe empty state (1379141033).
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val st = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val tray = Path().apply {
            moveTo(w * 0.20f, h * 0.24f)
            lineTo(w * 0.80f, h * 0.24f)
            lineTo(w * 0.90f, h * 0.54f)
            lineTo(w * 0.90f, h * 0.74f)
            cubicTo(w * 0.90f, h * 0.80f, w * 0.86f, h * 0.84f, w * 0.80f, h * 0.84f)
            lineTo(w * 0.20f, h * 0.84f)
            cubicTo(w * 0.14f, h * 0.84f, w * 0.10f, h * 0.80f, w * 0.10f, h * 0.74f)
            lineTo(w * 0.10f, h * 0.54f)
            close()
        }
        drawPath(tray, color.copy(alpha = 0.45f), style = st)
        val lip = Path().apply {
            moveTo(w * 0.10f, h * 0.54f)
            lineTo(w * 0.34f, h * 0.54f)
            cubicTo(w * 0.38f, h * 0.68f, w * 0.62f, h * 0.68f, w * 0.66f, h * 0.54f)
            lineTo(w * 0.90f, h * 0.54f)
        }
        drawPath(lip, color.copy(alpha = 0.75f), style = st)
    }
}

@Composable
fun FileTxtIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val doc = Path().apply {
            moveTo(w * 0.24f, w * 0.14f)
            lineTo(w * 0.60f, w * 0.14f)
            lineTo(w * 0.80f, w * 0.34f)
            lineTo(w * 0.80f, w * 0.84f)
            lineTo(w * 0.24f, w * 0.84f)
            close()
        }
        drawPath(doc, color, style = st)
        val fold = Path().apply {
            moveTo(w * 0.60f, w * 0.14f)
            lineTo(w * 0.60f, w * 0.34f)
            lineTo(w * 0.80f, w * 0.34f)
        }
        drawPath(fold, color, style = st)
        drawLine(color, Offset(w * 0.36f, w * 0.54f), Offset(w * 0.68f, w * 0.54f), st.width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.36f, w * 0.69f), Offset(w * 0.58f, w * 0.69f), st.width, StrokeCap.Round)
    }
}

@Composable
fun DownloadIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(color, Offset(w * 0.50f, w * 0.16f), Offset(w * 0.50f, w * 0.62f), st.width, StrokeCap.Round)
        val arr = Path().apply {
            moveTo(w * 0.34f, w * 0.46f)
            lineTo(w * 0.50f, w * 0.62f)
            lineTo(w * 0.66f, w * 0.46f)
        }
        drawPath(arr, color, style = st)
        val tray = Path().apply {
            moveTo(w * 0.20f, w * 0.64f)
            lineTo(w * 0.20f, w * 0.78f)
            cubicTo(w * 0.20f, w * 0.84f, w * 0.24f, w * 0.86f, w * 0.30f, w * 0.86f)
            lineTo(w * 0.70f, w * 0.86f)
            cubicTo(w * 0.76f, w * 0.86f, w * 0.80f, w * 0.84f, w * 0.80f, w * 0.78f)
            lineTo(w * 0.80f, w * 0.64f)
        }
        drawPath(tray, color, style = st)
    }
}

@Composable
fun PowerIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.095f, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.50f, w * 0.14f), Offset(w * 0.50f, w * 0.48f), st.width, StrokeCap.Round)
        drawArc(
            color = color,
            startAngle = -52f,
            sweepAngle = 284f,
            useCenter = false,
            topLeft = Offset(w * 0.18f, w * 0.20f),
            size = Size(w * 0.64f, w * 0.64f),
            style = st,
        )
    }
}

@Composable
fun BookmarkIcon(color: Color, filled: Boolean = false, modifier: Modifier = Modifier, size: Dp = 17.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val path = Path().apply {
            moveTo(w * 0.26f, w * 0.16f)
            lineTo(w * 0.74f, w * 0.16f)
            lineTo(w * 0.74f, w * 0.86f)
            lineTo(w * 0.50f, w * 0.68f)
            lineTo(w * 0.26f, w * 0.86f)
            close()
        }
        if (filled) {
            drawPath(path, color)
        } else {
            drawPath(path, color, style = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
fun AppsIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 17.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val r = CornerRadius(w * 0.06f, w * 0.06f)
        val s = Size(w * 0.28f, w * 0.28f)
        drawRoundRect(color, Offset(w * 0.16f, w * 0.16f), s, r, style = st)
        drawRoundRect(color, Offset(w * 0.56f, w * 0.16f), s, r, style = st)
        drawRoundRect(color, Offset(w * 0.16f, w * 0.56f), s, r, style = st)
        drawRoundRect(color, Offset(w * 0.56f, w * 0.56f), s, r, style = st)
    }
}

@Composable
fun NextNodeIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.10f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.22f, w * 0.22f)
            lineTo(w * 0.58f, w * 0.50f)
            lineTo(w * 0.22f, w * 0.78f)
        }
        drawPath(p, color, style = st)
        drawLine(color, Offset(w * 0.74f, w * 0.22f), Offset(w * 0.74f, w * 0.78f), st.width, StrokeCap.Round)
    }
}

@Composable
fun PulseIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.10f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.10f, w * 0.54f)
            lineTo(w * 0.30f, w * 0.54f)
            lineTo(w * 0.42f, w * 0.22f)
            lineTo(w * 0.58f, w * 0.80f)
            lineTo(w * 0.70f, w * 0.46f)
            lineTo(w * 0.90f, w * 0.46f)
        }
        drawPath(p, color, style = st)
    }
}

@Composable
fun ShieldCheckIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 17.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val shield = Path().apply {
            moveTo(w * 0.50f, w * 0.12f)
            lineTo(w * 0.82f, w * 0.24f)
            lineTo(w * 0.82f, w * 0.52f)
            cubicTo(w * 0.82f, w * 0.72f, w * 0.66f, w * 0.84f, w * 0.50f, w * 0.90f)
            cubicTo(w * 0.34f, w * 0.84f, w * 0.18f, w * 0.72f, w * 0.18f, w * 0.52f)
            lineTo(w * 0.18f, w * 0.24f)
            close()
        }
        drawPath(shield, color, style = st)
        val check = Path().apply {
            moveTo(w * 0.35f, w * 0.52f)
            lineTo(w * 0.46f, w * 0.63f)
            lineTo(w * 0.66f, w * 0.40f)
        }
        drawPath(check, color, style = st)
    }
}

@Composable
fun PlusIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 15.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val sw = w * 0.11f
        drawLine(color, Offset(w * 0.50f, w * 0.18f), Offset(w * 0.50f, w * 0.82f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.18f, w * 0.50f), Offset(w * 0.82f, w * 0.50f), sw, StrokeCap.Round)
    }
}

@Composable
fun ChevronEndIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp, mirrorForRtl: Boolean = true) {
    val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    val flip = mirrorForRtl && dir == androidx.compose.ui.unit.LayoutDirection.Rtl
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            if (flip) {
                moveTo(w * 0.62f, w * 0.24f)
                lineTo(w * 0.36f, w * 0.50f)
                lineTo(w * 0.62f, w * 0.76f)
            } else {
                moveTo(w * 0.38f, w * 0.24f)
                lineTo(w * 0.64f, w * 0.50f)
                lineTo(w * 0.38f, w * 0.76f)
            }
        }
        drawPath(p, color, style = st)
    }
}

@Composable
fun SearchIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.10f, cap = StrokeCap.Round)
        drawCircle(color, radius = w * 0.28f, center = Offset(w * 0.43f, w * 0.43f), style = st)
        drawLine(color, Offset(w * 0.64f, w * 0.64f), Offset(w * 0.86f, w * 0.86f), st.width, StrokeCap.Round)
    }
}

@Composable
fun RefreshIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val sw = w * 0.10f
        val st = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawArc(
            color = color,
            startAngle = -35f,
            sweepAngle = 290f,
            useCenter = false,
            topLeft = Offset(w * 0.17f, w * 0.17f),
            size = Size(w * 0.66f, w * 0.66f),
            style = st,
        )
        val head = Path().apply {
            moveTo(w * 0.64f, w * 0.12f)
            lineTo(w * 0.82f, w * 0.28f)
            lineTo(w * 0.62f, w * 0.36f)
        }
        drawPath(head, color, style = st)
    }
}

@Composable
fun CloseIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val sw = w * 0.11f
        drawLine(color, Offset(w * 0.24f, w * 0.24f), Offset(w * 0.76f, w * 0.76f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.76f, w * 0.24f), Offset(w * 0.24f, w * 0.76f), sw, StrokeCap.Round)
    }
}

@Composable
fun CheckIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.20f, w * 0.52f)
            lineTo(w * 0.42f, w * 0.74f)
            lineTo(w * 0.82f, w * 0.28f)
        }
        drawPath(p, color, style = st)
    }
}

@Composable
fun EyeIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.095f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val eye = Path().apply {
            moveTo(w * 0.10f, w * 0.50f)
            cubicTo(w * 0.26f, w * 0.22f, w * 0.74f, w * 0.22f, w * 0.90f, w * 0.50f)
            cubicTo(w * 0.74f, w * 0.78f, w * 0.26f, w * 0.78f, w * 0.10f, w * 0.50f)
            close()
        }
        drawPath(eye, color, style = st)
        drawCircle(color, radius = w * 0.13f, center = Offset(w * 0.50f, w * 0.50f), style = st)
    }
}

@Composable
fun EyeOffIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.095f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val eye = Path().apply {
            moveTo(w * 0.10f, w * 0.50f)
            cubicTo(w * 0.26f, w * 0.22f, w * 0.74f, w * 0.22f, w * 0.90f, w * 0.50f)
            cubicTo(w * 0.74f, w * 0.78f, w * 0.26f, w * 0.78f, w * 0.10f, w * 0.50f)
            close()
        }
        drawPath(eye, color.copy(alpha = 0.65f), style = st)
        drawLine(color, Offset(w * 0.18f, w * 0.82f), Offset(w * 0.82f, w * 0.18f), w * 0.10f, StrokeCap.Round)
    }
}

/** QR code glyph: three finder squares + data dots, same monoline style. */
@Composable
fun QrIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun finder(x: Float, y: Float) {
            drawRoundRect(
                color = color,
                topLeft = Offset(w * x, w * y),
                size = Size(w * 0.30f, w * 0.30f),
                cornerRadius = CornerRadius(w * 0.07f, w * 0.07f),
                style = st,
            )
            drawCircle(color, radius = w * 0.055f, center = Offset(w * (x + 0.15f), w * (y + 0.15f)))
        }
        finder(0.08f, 0.08f)
        finder(0.62f, 0.08f)
        finder(0.08f, 0.62f)
        drawCircle(color, radius = w * 0.055f, center = Offset(w * 0.62f, w * 0.62f))
        drawCircle(color, radius = w * 0.055f, center = Offset(w * 0.80f, w * 0.80f))
        drawCircle(color, radius = w * 0.055f, center = Offset(w * 0.80f, w * 0.62f))
        drawCircle(color, radius = w * 0.055f, center = Offset(w * 0.62f, w * 0.80f))
    }
}

/** Filled paper plane — Telegram tab. Bold silhouette, legible at 18dp. */
@Composable
fun TelegramPlaneIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        // Official Telegram logo glyph (simple-icons "telegram" path,
        // 24x24 viewBox): filled circle with the paper plane knocked
        // out via even-odd fill, monochrome tint like the other nav
        // icons. Armin asked for the real logo.
        val path = PathParser().parsePathString(TELEGRAM_LOGO_PATH).toPath()
        path.fillType = PathFillType.EvenOdd
        path.transform(Matrix().apply { scale(w / 24f, w / 24f) })
        drawPath(path, color)
    }
}

private const val TELEGRAM_LOGO_PATH =
    "M11.944 0A12 12 0 0 0 0 12a12 12 0 0 0 12 12 12 12 0 0 0 12-12A12 12 0 0 0 12 0a12 12 0 0 0-.056 0zm4.962 7.224c.1-.002.321.023.465.14a.506.506 0 0 1 .171.325c.016.093.036.306.02.472-.18 1.898-.962 6.502-1.36 8.627-.168.9-.499 1.201-.82 1.23-.696.065-1.225-.46-1.9-.902-1.056-.693-1.653-1.124-2.678-1.8-1.185-.78-.417-1.21.258-1.91.177-.184 3.247-2.977 3.307-3.23.007-.032.014-.15-.056-.212s-.174-.041-.249-.024c-.106.024-1.793 1.14-5.061 3.345-.48.33-.913.49-1.302.48-.428-.008-1.252-.241-1.865-.44-.752-.245-1.349-.374-1.297-.789.027-.216.325-.437.893-.663 3.498-1.524 5.83-2.529 6.998-3.014 3.332-1.386 4.025-1.627 4.476-1.635z"

/** Back chevron (points to the start side; mirrors in RTL). */
@Composable
fun ChevronStartIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    val rtl = dir == androidx.compose.ui.unit.LayoutDirection.Rtl
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            if (rtl) {
                // Start side is right in RTL, so back points right.
                moveTo(w * 0.38f, w * 0.24f)
                lineTo(w * 0.64f, w * 0.50f)
                lineTo(w * 0.38f, w * 0.76f)
            } else {
                moveTo(w * 0.62f, w * 0.24f)
                lineTo(w * 0.36f, w * 0.50f)
                lineTo(w * 0.62f, w * 0.76f)
            }
        }
        drawPath(p, color, style = st)
    }
}

@Composable
fun PhotoIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.14f, w * 0.18f),
            size = Size(w * 0.72f, w * 0.64f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
            style = st,
        )
        drawCircle(color, radius = w * 0.07f, center = Offset(w * 0.34f, w * 0.38f))
        val hills = Path().apply {
            moveTo(w * 0.16f, w * 0.78f)
            lineTo(w * 0.42f, w * 0.52f)
            lineTo(w * 0.58f, w * 0.66f)
            lineTo(w * 0.68f, w * 0.56f)
            lineTo(w * 0.84f, w * 0.78f)
        }
        drawPath(hills, color, style = st)
    }
}

@Composable
fun VideoIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.12f, w * 0.24f),
            size = Size(w * 0.52f, w * 0.52f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
            style = st,
        )
        val lens = Path().apply {
            moveTo(w * 0.64f, w * 0.42f)
            lineTo(w * 0.88f, w * 0.30f)
            lineTo(w * 0.88f, w * 0.70f)
            lineTo(w * 0.64f, w * 0.58f)
        }
        drawPath(lens, color, style = st)
    }
}

@Composable
fun AudioIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // Music note: stem + flag + head.
        drawLine(color, Offset(w * 0.62f, w * 0.18f), Offset(w * 0.62f, w * 0.66f), st.width, StrokeCap.Round)
        val flag = Path().apply {
            moveTo(w * 0.62f, w * 0.18f)
            cubicTo(w * 0.74f, w * 0.22f, w * 0.82f, w * 0.30f, w * 0.84f, w * 0.42f)
        }
        drawPath(flag, color, style = st)
        drawOval(
            color = color,
            topLeft = Offset(w * 0.30f, w * 0.62f),
            size = Size(w * 0.34f, w * 0.24f),
            style = st,
        )
    }
}

@Composable
fun PollIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val sw = w * 0.11f
        drawLine(color, Offset(w * 0.24f, w * 0.82f), Offset(w * 0.24f, w * 0.52f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.50f, w * 0.82f), Offset(w * 0.50f, w * 0.24f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.76f, w * 0.82f), Offset(w * 0.76f, w * 0.40f), sw, StrokeCap.Round)
    }
}

@Composable
fun LocationIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val pin = Path().apply {
            moveTo(w * 0.50f, w * 0.88f)
            cubicTo(w * 0.50f, w * 0.88f, w * 0.20f, w * 0.60f, w * 0.20f, w * 0.40f)
            cubicTo(w * 0.20f, w * 0.24f, w * 0.33f, w * 0.13f, w * 0.50f, w * 0.13f)
            cubicTo(w * 0.67f, w * 0.13f, w * 0.80f, w * 0.24f, w * 0.80f, w * 0.40f)
            cubicTo(w * 0.80f, w * 0.60f, w * 0.50f, w * 0.88f, w * 0.50f, w * 0.88f)
            close()
        }
        drawPath(pin, color, style = st)
        drawCircle(color, radius = w * 0.10f, center = Offset(w * 0.50f, w * 0.40f), style = st)
    }
}

@Composable
fun PersonIcon(color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawCircle(color, radius = w * 0.16f, center = Offset(w * 0.50f, w * 0.34f), style = st)
        val shoulders = Path().apply {
            moveTo(w * 0.18f, w * 0.84f)
            cubicTo(w * 0.22f, w * 0.64f, w * 0.36f, w * 0.56f, w * 0.50f, w * 0.56f)
            cubicTo(w * 0.64f, w * 0.56f, w * 0.78f, w * 0.64f, w * 0.82f, w * 0.84f)
        }
        drawPath(shoulders, color, style = st)
    }
}
