package dev.frontconsole.launcher

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")
private val dateFormat = DateTimeFormatter.ofPattern("M월 d일 EEEE", Locale.KOREAN)

@Composable
internal fun ClockCard(now: LocalDateTime, edit: Boolean = false) {
    val state = if (LocalInspectionMode.current) WeatherState() else weatherModel().state
    val forecast = state.forecast
    val night = forecast?.let { !it.daylight } ?: (now.hour !in 6..17)
    val sky = if (Tokens.dark) listOf(Color(0xFF143A86), Color(0xFF245BC1), Color(0xFF3579CA))
        else listOf(Color(0xFF1364EB), Color(0xFF287AF0), Color(0xFF438DE3))
    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.linearGradient(sky))) {
        val square = maxWidth >= 130.dp && maxHeight >= 130.dp
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val width = maxWidth.value
        val height = maxHeight.value
        val inset = minOf(maxWidth, maxHeight) * .082f
        val wide = height < 130f && width >= 140f
        val font = minOf(width * (if (wide) .16f else .215f), height * .33f) / scale
        val dateSize = (minOf(width, height) * .071f).coerceIn(11f, 18f) / scale
        val detail = (width * .067f).coerceIn(11f, 16f) / scale
        val city = state.city.name
        val value = forecast?.let { "${it.temperature}°" } ?: if (state.loading) "…" else "날씨"
        if (wide) {
            Row(Modifier.fillMaxSize().padding(inset), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(now.format(timeFormat), fontSize = font.sp, lineHeight = (font * 1.12f).sp,
                        fontWeight = FontWeight.Bold, letterSpacing = (-.045 * font).sp,
                        color = Color.White, maxLines = 1)
                    Text(if (width >= 204) now.format(dateFormat) else "${now.monthValue}월 ${now.dayOfMonth}일",
                        color = Color.White, fontSize = dateSize.sp, lineHeight = (dateSize * 1.3f).sp, maxLines = 1)
                    if (forecast != null) WeatherCredit(edit, forecast.source)
                }
                Column(Modifier.weight(1.1f)) {
                    Text("$city $value", color = Color.White, fontSize = detail.sp,
                        fontWeight = FontWeight.Bold, lineHeight = (detail * 1.3f).sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(state.summary, color = Color.White, fontSize = dateSize.sp,
                        lineHeight = (dateSize * 1.25f).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            return@BoxWithConstraints
        }
        if (square) {
            Column(Modifier.align(Alignment.TopEnd).padding(top = inset, end = inset * .5f),
                horizontalAlignment = Alignment.CenterHorizontally) {
                SkyArt(night, forecast?.sky, Modifier.size((width * .31f).dp))
                if (forecast != null) WeatherCredit(edit, forecast.source)
            }
        }
        Column(Modifier.fillMaxSize().padding(inset),
            verticalArrangement = if (square) Arrangement.Top else Arrangement.Center) {
            Text(now.format(timeFormat), fontSize = font.sp, lineHeight = (font * 1.12f).sp,
                fontWeight = FontWeight.Bold, letterSpacing = (-.045 * font).sp,
                color = Color.White, maxLines = 1)
            Text(if (width > 125) now.format(dateFormat) else "${now.monthValue}월 ${now.dayOfMonth}일",
                color = Color.White, fontSize = dateSize.sp, maxLines = 1,
                lineHeight = (dateSize * 1.3f).sp, fontWeight = FontWeight.Medium)
            if (square) {
                Spacer(Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val temperature = width * .12f / scale
                    Text(value, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1,
                        fontSize = temperature.sp, lineHeight = (temperature * 1.2f).sp)
                    val caption = if (forecast == null || width < 178f) city else "$city · ${forecast.sky.label}"
                    Text(caption, Modifier.padding(start = inset * .45f),
                        fontWeight = FontWeight.SemiBold, color = Color.White,
                        fontSize = detail.sp, lineHeight = (detail * 1.25f).sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(state.summary, Modifier.padding(top = inset * .25f), color = Color.White,
                    fontSize = detail.sp, lineHeight = (detail * 1.3f).sp, fontWeight = FontWeight.Medium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else {
                val caption = if (state.offline && forecast != null) "$value · 저장됨" else "$city $value"
                Text(caption, color = Color.White, fontWeight = FontWeight.Medium, fontSize = dateSize.sp,
                    lineHeight = (dateSize * 1.3f).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (height >= 155) {
                    Text(state.summary, Modifier.padding(top = 6.dp), color = Color.White, fontSize = dateSize.sp,
                        lineHeight = (dateSize * 1.3f).sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                if (forecast != null) WeatherCredit(edit, forecast.source)
            }
        }
    }
}

@Composable
private fun WeatherCredit(edit: Boolean, source: WeatherSource) {
    val handler = LocalUriHandler.current
    val size = 10f / LocalDensity.current.fontScale.coerceAtLeast(1f)
    Text("기상청", if (edit) Modifier else Modifier.clickable {
        runCatching { handler.openUri(source.link) }
    }, fontSize = size.sp, lineHeight = (size * 1.15f).sp, color = Color.White.copy(.92f), maxLines = 1)
}

@Composable
private fun SkyArt(night: Boolean, condition: Sky?, modifier: Modifier) {
    Canvas(modifier) {
        val unit = size.width / 100f
        withTransform({ scale(unit, unit, Offset.Zero) }) {
            val wet = condition == Sky.RAIN || condition == Sky.SHOWER || condition == Sky.SNOW ||
                condition == Sky.MIXED || condition == Sky.STORM
            val cover = wet || condition == Sky.FOG || condition == Sky.CLOUDY
            if (!cover) {
                if (night) {
                    drawPath(Path().apply {
                        moveTo(60f, 5f)
                        cubicTo(44f, 37f, 71f, 56f, 90f, 44f)
                        cubicTo(92f, 63f, 72f, 74f, 55f, 69f)
                        cubicTo(18f, 58f, 25f, 7f, 60f, 5f)
                    }, Brush.radialGradient(listOf(Color(0xFFFFFBDC), Color(0xFFFFDB77), Color(0xFFFFA536)),
                        Offset(38f, 20f), 60f))
                } else {
                    drawCircle(Brush.radialGradient(listOf(Color(0xFFFFF8B0), Color(0xFFFFD54D), Color(0xFFFFA52E)),
                        Offset(50f, 20f), 46f), 31f, Offset(59f, 38f))
                }
            }
            fun star(x: Float, y: Float, r: Float) {
                drawPath(Path().apply {
                    moveTo(x, y - r)
                    quadraticTo(x, y, x + r * .8f, y)
                    quadraticTo(x, y, x, y + r)
                    quadraticTo(x, y, x - r * .8f, y)
                    quadraticTo(x, y, x, y - r)
                }, Color.White.copy(.95f))
            }
            star(16f, 18f, 6f)
            if (night || cover) star(78f, 16f, 9f)
            if (condition == Sky.CLEAR) {
                star(25f, 74f, 8f)
                return@withTransform
            }
            val cloud = Path().apply {
                moveTo(25f, 76f)
                cubicTo(0f, 76f, 1f, 45f, 25f, 45f)
                cubicTo(30f, 16f, 69f, 18f, 72f, 43f)
                cubicTo(100f, 42f, 100f, 76f, 75f, 76f)
                close()
            }
            withTransform({
                if (!cover) {
                    translate(2f, 29f)
                    scale(.76f, .76f, Offset.Zero)
                }
            }) {
                drawPath(cloud, Brush.verticalGradient(listOf(Color.White, Color(0xFFE5F3FF), Color(0xFFA9D6FF)),
                    24f, 78f))
            }
            if (wet) for (x in listOf(30f, 52f, 74f)) {
                when (condition) {
                    Sky.SNOW, Sky.MIXED -> star(x, 88f, 7f)
                    Sky.STORM -> if (x == 52f) drawPath(Path().apply {
                        moveTo(49f, 64f)
                        lineTo(65f, 64f)
                        lineTo(55f, 79f)
                        lineTo(65f, 79f)
                        lineTo(40f, 100f)
                        lineTo(47f, 83f)
                        lineTo(39f, 83f)
                        close()
                    }, Color(0xFFFFD54D))
                    else -> drawLine(Color(0xFFD6F0FF), Offset(x, 84f), Offset(x-5f, 94f), 5f, StrokeCap.Round)
                }
            }
            if (condition == Sky.FOG) {
                drawLine(Color.White, Offset(30f, 86f), Offset(82f, 86f), 4f, StrokeCap.Round)
                drawLine(Color.White, Offset(17f, 96f), Offset(69f, 96f), 4f, StrokeCap.Round)
            }
        }
    }
}
