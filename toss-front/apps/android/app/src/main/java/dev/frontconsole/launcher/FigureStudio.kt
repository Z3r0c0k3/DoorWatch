package dev.frontconsole.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val cameraSaver = listSaver<Orbit, Any>(
    save = { listOf(it.yaw, it.zoom, it.spinning, it.reset, it.pitch) },
    restore = { Orbit(it[0] as Float, it[1] as Float, it[2] as Boolean, it[3] as Int, it[4] as Float) }
)

// This route deliberately lives outside the saved page list and its widget grid.
@Composable
internal fun FigureStudio(selected: FigureModel, onBack: () -> Unit, onSettings: () -> Unit) {
    BackHandler(onBack = onBack)
    val model = selected.copy(fullBody = true)
    var orbit by rememberSaveable(model.kind, model.customId, stateSaver = cameraSaver) {
        mutableStateOf(Orbit())
    }
    var loaded by remember(model) { mutableStateOf<Boolean?>(null) }
    val conversation = rememberConversation(model)
    val pose by produceState(Daypart.at(LocalTime.now().hour)) {
        while (true) {
            value = Daypart.at(LocalTime.now().hour)
            delay(60_000L - System.currentTimeMillis() % 60_000L)
        }
    }
    val dark = Tokens.dark
    val backdrop = if (dark) listOf(Color(0xFF121722), Color(0xFF212C48), Color(0xFF161C2C))
                   else listOf(Color(0xFFF5F9FF), Color(0xFFE2EDFF), Color(0xFFF4F6FC))
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(backdrop)).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).heightIn(min = 60.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                StudioIcon(StudioSymbol.BACK, Tokens.text, "홈으로 돌아가기")
            }
            Text("디지털 피규어", Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.Bold,
                color = Tokens.text)
            TextButton(onClick = onSettings) {
                StudioIcon(StudioSymbol.SETTINGS, Tokens.text)
                Spacer(Modifier.width(5.dp))
                Text("피규어 설정", color = Tokens.text, fontWeight = FontWeight.SemiBold)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val wide = maxWidth > maxHeight * 1.32f
            val panelWidth = minOf(maxWidth * .48f, 392.dp)
            val speech: @Composable () -> Unit = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(model.kind.label, color = Tokens.accent, fontSize = 16.sp,
                        fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 9.dp))
                    Text(conversation.reply?.line ?: pose.greeting(model.kind),
                        Modifier.background(Tokens.card, RoundedCornerShape(21.dp))
                            .padding(horizontal = 22.dp, vertical = 12.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        color = Tokens.text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                    val tip = Tokens.card
                    Canvas(Modifier.size(18.dp, 9.dp)) {
                        drawPath(Path().apply {
                            lineTo(size.width, 0f)
                            lineTo(center.x, size.height)
                            close()
                        }, tip)
                    }
                }
            }
            val stage: @Composable (Modifier) -> Unit = { modifier ->
                Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
                    DisplayBase(dark, orbit, model.kind == Figure.ELLEN)
                    if (loaded == false) {
                        TextButton(onClick = onSettings) { Text("다른 피규어 고르기", color = Tokens.accent) }
                    } else {
                        if (loaded == null) CircularProgressIndicator(color = Tokens.accent)
                        FigureSurface(model, pose, conversation.reply?.motion, orbit, Modifier.fillMaxSize()) {
                            loaded = it
                        }
                        Box(Modifier.matchParentSize()
                            .semantics { contentDescription = "${model.kind.label} 3D 피규어" }
                            .pointerInput(model) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    orbit = orbit.drag(pan.x * 270f / size.width.coerceAtLeast(1), zoom,
                                        pan.y * 150f / size.height.coerceAtLeast(1))
                                }
                            }
                            .clickable(enabled = loaded == true, onClickLabel = "말 걸기",
                                onClick = conversation::touch))
                        val tilt = orbit.pitch.roundToInt()
                        if (tilt != 0) {
                            Text(if (tilt > 0) "위 ${tilt}°" else "아래 ${-tilt}°",
                                Modifier.align(Alignment.TopEnd).padding(14.dp)
                                    .background(Tokens.card.copy(alpha = .9f), CircleShape)
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                color = Tokens.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        val enlarged = orbit.zoom > 1.15f
                        IconButton(onClick = {
                            orbit = orbit.copy(zoom = if (enlarged) 1f else 1.75f)
                        }, modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp)
                            .background(Tokens.card.copy(alpha = .9f), CircleShape)) {
                            StudioIcon(if (enlarged) StudioSymbol.MINUS else StudioSymbol.PLUS,
                                Tokens.text, if (enlarged) "원래 크기" else "확대")
                        }
                    }
                }
            }
            val controls: @Composable () -> Unit = {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.widthIn(max = 480.dp).padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("상하좌우로 돌리고 두 손가락으로 확대해 보세요",
                        color = Tokens.subdued, fontSize = 14.sp, modifier = Modifier.padding(bottom = 15.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StudioButton("정면", StudioSymbol.FRONT, false) { orbit = orbit.front() }
                        StudioButton(if (orbit.spinning) "회전 정지" else "자동 회전", StudioSymbol.SPIN,
                            orbit.spinning) { orbit = orbit.copy(spinning = !orbit.spinning) }
                        StudioButton("말 걸기", StudioSymbol.TALK, true, loaded == true, conversation::touch)
                    }
                }
            }
            if (wide) Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                stage(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(panelWidth).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    speech()
                    Spacer(Modifier.height(22.dp))
                    controls()
                }
            } else Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                speech()
                stage(Modifier.weight(1f).fillMaxWidth())
                controls()
            }
        }
    }
}

@Composable
private fun DisplayBase(dark: Boolean, orbit: Orbit, ellen: Boolean) {
    val sparkle = if (dark) Color(0x99BECFFF) else Color.White
    val base = if (dark) Color(0xFF38496A) else Color(0xFFD0DEF6)
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        for ((x,y,r) in listOf(Triple(.18f,.25f,7f), Triple(.78f,.16f,5f),
            Triple(.84f,.55f,9f), Triple(.13f,.66f,5f))) {
            val c = Offset(w*x,h*y)
            val d = r.dp.toPx()
            drawPath(Path().apply {
                moveTo(c.x,c.y-d)
                quadraticTo(c.x,c.y,c.x+d*.78f,c.y)
                quadraticTo(c.x,c.y,c.x,c.y+d)
                quadraticTo(c.x,c.y,c.x-d*.78f,c.y)
                quadraticTo(c.x,c.y,c.x,c.y-d)
            },sparkle)
        }
        val pitch = orbit.pitchRadians
        val extent = orbit.halfHeight(w.toDouble() / h, ellen).toFloat()
        val ground = h * (.5f + .5f * (if (ellen) 32.2f else .85f) * cos(pitch).toFloat() / extent)
        val radius = if (ellen) 12f * h / extent else minOf(.39f*w, .29f*h) * orbit.zoom
        val size = Size(2*radius, radius * maxOf(.21f, 2f * abs(sin(pitch)).toFloat()))
        val start = Offset(w/2-radius,ground-size.height/2)
        drawOval(base.copy(alpha=.6f), start, size)
        drawOval(sparkle.copy(alpha=.48f), start, size, style=Stroke(1.dp.toPx()))
        drawOval(base, start + Offset(size.width*.25f,size.height*.31f), Size(radius,size.height*.38f))
    }
}

@Composable
private fun RowScope.StudioButton(label: String, icon: StudioSymbol, accent: Boolean,
                                  enabled: Boolean = true, click: () -> Unit) {
    val color = if (accent) Color.White else Tokens.text
    Row(Modifier.weight(if (icon == StudioSymbol.FRONT) .8f else 1f)
        .heightIn(min = 58.dp).clip(RoundedCornerShape(18.dp))
        .background(if (accent && enabled) Tokens.primary else Tokens.card)
        .clickable(enabled = enabled, role = Role.Button, onClick = click)
        .padding(vertical = 9.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        val ink = if (enabled) color else Tokens.subdued
        BoxWithConstraints(contentAlignment = Alignment.Center) {
            val showIcon = maxWidth >= 92.dp || (icon == StudioSymbol.FRONT && maxWidth >= 66.dp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showIcon) {
                    StudioIcon(icon, ink)
                    Spacer(Modifier.width(5.dp))
                }
                Text(label, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = ink, maxLines = 1)
            }
        }
    }
}

private enum class StudioSymbol { BACK, SETTINGS, PLUS, MINUS, FRONT, SPIN, TALK }

@Composable
private fun StudioIcon(icon: StudioSymbol, ink: Color, label: String? = null) {
    Canvas(Modifier.size(21.dp).then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)) {
        val unit = size.width / 24
        val outline = Stroke(unit*2, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun point(x: Int, y: Int) = Offset(x*unit,y*unit)
        fun line(a: Int, b: Int, c: Int, d: Int) =
            drawLine(ink, point(a,b), point(c,d), unit*2, StrokeCap.Round)
        when (icon) {
            StudioSymbol.BACK -> { line(15,3,6,12); line(6,12,15,21) }
            StudioSymbol.SETTINGS -> {
                line(2,7,5,7); line(11,7,22,7); line(2,17,13,17); line(19,17,22,17)
                drawCircle(ink,unit*3,point(8,7),style=outline)
                drawCircle(ink,unit*3,point(16,17),style=outline)
            }
            StudioSymbol.PLUS, StudioSymbol.MINUS -> {
                drawCircle(ink,7.5f*unit,point(10,10),style=outline)
                line(16,16,22,22); line(7,10,13,10)
                if (icon == StudioSymbol.PLUS) line(10,7,10,13)
            }
            StudioSymbol.FRONT -> {
                drawCircle(ink,unit*8,style=outline)
                drawCircle(ink,unit*2.5f)
                line(1,12,5,12); line(19,12,23,12); line(12,1,12,5); line(12,19,12,23)
            }
            StudioSymbol.SPIN -> {
                drawArc(ink,42f,278f,false,point(2,4),Size(20*unit,16*unit),style=outline)
                line(20,2,20,8); line(20,8,14,8)
            }
            StudioSymbol.TALK -> {
                drawRoundRect(ink,point(2,3),Size(20*unit,15*unit),
                    androidx.compose.ui.geometry.CornerRadius(unit*6),style=outline)
                line(8,18,6,22); line(6,22,12,18)
                for (i in 8..16 step 4) drawCircle(ink,unit*1.15f,point(i,11))
            }
        }
    }
}
