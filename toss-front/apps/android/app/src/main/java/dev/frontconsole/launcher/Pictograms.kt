package dev.frontconsole.launcher

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

@Composable
internal fun Pictogram(kind: String, modifier: Modifier = Modifier, day: Int = 1) {
    if (kind == "nethunter") {
        Image(painterResource(R.drawable.kali_dragon), contentDescription = null,
            modifier.size(42.dp).background(Color(0xff152446), RoundedCornerShape(26)))
        return
    }
    val isCalendar = kind in listOf("next", "agenda", "month", "calendar_status")
    val numberPaint = if (isCalendar) remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            textSize = 20f
            textAlign = Paint.Align.CENTER
            color = 0xff26354d.toInt()
        }
    } else null
    Canvas(modifier.size(42.dp)) {
        val side = size.minDimension
        val factor = side / 48f
        withTransform({
            translate((size.width - side) / 2, (size.height - side) / 2)
            scale(factor, factor, Offset.Zero)
        }) {
            when {
                numberPaint != null -> calendar(day, numberPaint)
                kind == "pinned" || kind == "recent" || kind == "quick" -> memo()
                kind == "checklist" -> checklist()
                kind == "pc_status" || kind == "sync" -> laptop()
                kind == "clipboard" -> clipboard()
                kind == "pc_controls" -> headphones()
                kind == "nethunter_terminal" -> terminal()
                kind == "homelab" -> server()
                else -> {
                    tile(4f, 4f, 18f, 18f, 6f, 0xff78c8ff, 0xff1673ff)
                    tile(26f, 4f, 18f, 18f, 6f, 0xffffb9a6, 0xffff646f)
                    tile(4f, 26f, 18f, 18f, 6f, 0xffffe786, 0xffffae25)
                    tile(26f, 26f, 18f, 18f, 6f, 0xff68efc4, 0xff08ba9a)
                }
            }
        }
    }
}

// Shared 48-unit viewport. A darker lower edge gives each soft tile depth on both themes.
private fun DrawScope.tile(x: Float, y: Float, w: Float, h: Float, radius: Float,
                           light: Long, dark: Long, lift: Float = 1.5f) {
    val bounds = Size(w, h)
    val corner = CornerRadius(radius)
    if (lift > 0) {
        drawRoundRect(Color(0x17213146), Offset(x, y + lift + 1f), bounds, corner)
        drawRoundRect(Color(dark), Offset(x, y + lift), bounds, corner)
        drawRoundRect(Color(0x27213146), Offset(x, y + lift), bounds, corner)
    }
    val gradient = Brush.linearGradient(listOf(Color(light), Color(dark)), Offset(x, y), Offset(x + w * .6f, y + h))
    drawRoundRect(gradient, Offset(x, y), bounds, corner)
}

private fun DrawScope.line(x: Float, y: Float, endX: Float, endY: Float, color: Long, width: Float = 3f) {
    drawLine(Color(color), Offset(x, y), Offset(endX, endY), width, StrokeCap.Round)
}

private fun DrawScope.calendar(day: Int, paint: Paint) {
    tile(4f, 7f, 40f, 36f, 8f, 0xffffffff, 0xffe6edf6, lift = 2f)
    tile(4f, 6f, 40f, 12f, 7f, 0xffff9087, 0xffff495e, lift = 0f)
    drawRect(Color(0xffff5465), Offset(4f, 12f), Size(40f, 5f))
    for (x in listOf(14f, 34f)) {
        drawCircle(Color(0xffcd394a), 3.1f, Offset(x, 10.5f))
        tile(x - 2f, 2f, 4f, 10f, 2f, 0xffbdcde2, 0xff738299, lift = .7f)
    }
    drawContext.canvas.nativeCanvas.drawText(day.toString(), 24f, 37f, paint)
}

private fun DrawScope.memo() = rotate(-7f, Offset(24f, 24f)) {
    val paper = Path().apply {
        moveTo(13f, 5f)
        lineTo(35f, 5f)
        quadraticTo(42f, 5f, 42f, 12f)
        lineTo(42f, 30f)
        lineTo(30f, 42f)
        lineTo(13f, 42f)
        quadraticTo(6f, 42f, 6f, 35f)
        lineTo(6f, 12f)
        quadraticTo(6f, 5f, 13f, 5f)
        close()
    }
    withTransform({ translate(0f, 2f) }) { drawPath(paper, Color(0xffeda325)) }
    drawPath(paper, Brush.linearGradient(listOf(Color(0xffffec91), Color(0xffffc432)),
        Offset(8f, 5f), Offset(34f, 42f)))
    line(14f, 16f, 33f, 16f, 0xffda8c14)
    line(14f, 23f, 28f, 23f, 0xffe59b1c)
    line(14f, 30f, 21f, 30f, 0xffe59b1c)
    val fold = Path().apply {
        moveTo(30f, 42f)
        lineTo(30f, 35f)
        quadraticTo(30f, 30f, 35f, 30f)
        lineTo(42f, 30f)
        close()
    }
    drawPath(fold, Brush.linearGradient(listOf(Color.White, Color(0xffffe595)), Offset(31f, 30f), Offset(37f, 38f)))
}

private fun DrawScope.checklist() {
    tile(6f, 5f, 36f, 38f, 8f, 0xff69e9c6, 0xff08b49a)
    tile(16f, 2f, 16f, 7f, 3.5f, 0xffe8fff8, 0xffa3f5db)
    for (y in listOf(18f, 30f)) {
        line(12f, y, 15f, y + 3f, 0xffffffff)
        line(15f, y + 3f, 20f, y - 3f, 0xffffffff)
        line(26f, y, 35f, y, 0xffdefff7)
    }
}

private fun DrawScope.clipboard() {
    tile(6f, 6f, 30f, 35f, 7f, 0xff8aafff, 0xff3778fb)
    tile(13f, 3f, 16f, 7f, 3f, 0xffbad5ff, 0xff88b4ff)
    tile(16f, 15f, 27f, 29f, 6f, 0xfff4faff, 0xffbddbff)
    line(22f, 24f, 37f, 24f, 0xff498bf8)
    line(22f, 30f, 33f, 30f, 0xff75a7ff)
}

private fun DrawScope.laptop() {
    tile(5f, 7f, 38f, 29f, 5f, 0xffabbcd2, 0xff546885)
    tile(8f, 10f, 32f, 23f, 2.5f, 0xff8cd8ff, 0xff2676fe, lift = 0f)
    val wave = Path().apply {
        moveTo(9f, 32f)
        cubicTo(19f, 30f, 24f, 15f, 40f, 15f)
        lineTo(40f, 30f)
        quadraticTo(40f, 33f, 37f, 33f)
        lineTo(11f, 33f)
        close()
    }
    drawPath(wave, Brush.linearGradient(listOf(Color(0xff56aeff), Color(0xff195af4)), Offset(20f, 16f), Offset(35f, 33f)))
    tile(1f, 35f, 46f, 5f, 2.5f, 0xffeff4fa, 0xffb6c5d8)
    line(20f, 36f, 28f, 36f, 0xff8ca3c2, 2.5f)
}

private fun DrawScope.headphones() {
    drawArc(Brush.verticalGradient(listOf(Color(0xffb298ff), Color(0xff6942e4)), 3f, 26f),
        180f, 180f, false, Offset(7f, 6f), Size(34f, 36f), style = Stroke(6f, cap = StrokeCap.Round))
    for (x in listOf(3f, 31f)) tile(x, 21f, 14f, 21f, 6f, 0xffc5b2ff, 0xff7851f0)
}

private fun DrawScope.terminal() {
    tile(3f, 6f, 42f, 35f, 8f, 0xff657991, 0xff25344c)
    for (x in listOf(10f, 16f, 22f)) drawCircle(Color(0xffcddcec), 1.6f, Offset(x, 13f))
    line(12f, 22f, 18f, 27f, 0xff77f3c7)
    line(18f, 27f, 12f, 32f, 0xff77f3c7)
    line(24f, 32f, 34f, 32f, 0xffe1ecfb)
}

private fun DrawScope.server() {
    for (y in listOf(6f, 25f)) {
        tile(4f, y, 40f, 16f, 6f, 0xffaec6eb, 0xff617fa9)
        line(12f, y + 8f, 22f, y + 8f, 0xff4a6185)
        drawCircle(Color(0xff74ffcb), 2.5f, Offset(36f, y + 8f))
    }
}
