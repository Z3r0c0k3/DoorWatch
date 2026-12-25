package dev.frontconsole.launcher

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

@Composable
internal fun HomeFigure(model: FigureModel, pose: Daypart, edit: Boolean, actions: WidgetActions) {
    val conversation = rememberConversation(model)
    var failed by remember(model) { mutableStateOf(false) }
    val interactive = model.kind.interactive && !failed
    val label = if (interactive) "디지털 피규어 열기" else "피규어 바꾸기"
    val tap = if (interactive) conversation::touch else actions.figure
    Box(Modifier.fillMaxSize().then(if (edit) Modifier else Modifier.combinedClickable(
        onLongClick = actions.enterEdit, onClick = tap,
        onClickLabel = if (interactive) "말 걸기" else label))) {
        FigureCard(model, pose, reply = if (edit) null else conversation.reply) { failed = !it }
        if (!edit) {
            val dot = Tokens.text.copy(alpha = .7f)
            IconButton(onClick = if (interactive) actions.studio else actions.figure,
                modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).size(48.dp)
                    .semantics { contentDescription = label }) {
                Canvas(Modifier.size(28.dp).background(Tokens.card.copy(alpha = .72f), CircleShape)) {
                    for (i in -1..1) drawCircle(dot, 1.65.dp.toPx(), center + Offset(i * 5.dp.toPx(), 0f))
                }
            }
        }
    }
}

@Composable
internal fun FigureSurface(model: FigureModel, pose: Daypart, reaction: Reaction?, orbit: Orbit?,
                           modifier: Modifier, onLoaded: (Boolean) -> Unit) {
    val life by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = life == Lifecycle.State.RESUMED && LocalWindowInfo.current.isWindowFocused
    AndroidView(factory = { FigureView(it) }, modifier = modifier, update = { view ->
        view.report = { rendered, ok -> if (model == rendered) onLoaded(ok) }
        view.bind(model, pose, active, reaction, orbit)
    })
}

@Composable
internal fun FigureCard(model: FigureModel, pose: Daypart, reply: Reply? = null, onLoaded: (Boolean) -> Unit = {}) {
    val dark = Tokens.dark
    val dusk = pose == Daypart.EVENING
    val sleepy = pose == Daypart.DAWN || pose == Daypart.NIGHT
    val warm = model.kind == Figure.FOX
    val colors = when {
        dark && dusk -> listOf(Color(0xFF322C42), Color(0xFF48303C))
        dark && sleepy -> listOf(Color(0xFF1D294A), Color(0xFF303656))
        dark && warm -> listOf(Color(0xFF372D29), Color(0xFF4D3830))
        dark -> listOf(Color(0xFF1A2C44), Color(0xFF24416A))
        dusk -> listOf(Color(0xFFE6E6FF), Color(0xFFFFE3D5))
        sleepy -> listOf(Color(0xFFDAE3FF), Color(0xFFE9EAFF))
        warm -> listOf(Color(0xFFFFF6E6), Color(0xFFFFE3CA))
        else -> listOf(Color(0xFFE8F6FF), Color(0xFFCFE6FF))
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(colors))) {
        val caption = maxWidth > 132.dp && maxHeight > 132.dp
        val height = maxHeight
        val size = (minOf(maxWidth, maxHeight).value * .075f).coerceIn(13f, 19f)
        var result by remember(model) { mutableStateOf<Boolean?>(null) }
        Column(Modifier.fillMaxSize().padding(horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(top = height * .028f)
                .semantics { contentDescription = "${model.kind.label} · ${pose.label} 피규어" },
                contentAlignment = Alignment.Center) {
                FigureBackdrop(dark, model.kind != Figure.ELLEN || model.fullBody)
                if (LocalInspectionMode.current || result == false) {
                    CompanionArt(Modifier.fillMaxSize())
                } else {
                    if (result == null) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp,
                        color = Tokens.accent)
                    FigureSurface(model, pose, reply?.motion, null, Modifier.fillMaxSize()) { ok ->
                        result = ok
                        onLoaded(ok)
                    }
                    if (model.kind == Figure.ELLEN && !model.fullBody) {
                        val fade = androidx.compose.ui.graphics.lerp(colors.first(), colors.last(), .81f)
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.12f)
                            .background(Brush.verticalGradient(listOf(fade.copy(alpha = 0f), fade))))
                    }
                }
            }
            if (caption) Text(if (result == false) "다른 피규어 고르기" else reply?.line ?: pose.greeting(model.kind),
                Modifier.padding(top = height * .018f, bottom = height * .065f)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = if (reply != null) Tokens.accent else Tokens.text, fontSize = size.sp, lineHeight = (size * 1.28f).sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun FigureBackdrop(dark: Boolean, shadowVisible: Boolean) {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val shadow = if (dark) Color(0x5705091B) else Color(0x33284070)
        val base = Offset(w * .5f, h * .91f)
        val radius = minOf(w, h) * .36f
        drawContext.canvas.save()
        drawContext.transform.scale(1f, .18f, base)
        if (shadowVisible) drawCircle(Brush.radialGradient(listOf(shadow, Color.Transparent), base, radius), radius, base)
        drawContext.canvas.restore()
        fun spark(x: Float, y: Float, r: Float) {
            val path = Path().apply {
                moveTo(x, y - r)
                quadraticTo(x, y, x + r * .78f, y)
                quadraticTo(x, y, x, y + r)
                quadraticTo(x, y, x - r * .78f, y)
                quadraticTo(x, y, x, y - r)
            }
            drawPath(path, Color.White.copy(if (dark) .65f else .95f))
        }
        spark(.17f * w, .27f * h, .054f * h)
        spark(.82f * w, .58f * h, .044f * h)
        drawCircle(Color.White.copy(.7f), .013f * h, Offset(.22f * w, .69f * h))
        drawCircle(Color.White.copy(.6f), .011f * h, Offset(.74f * w, .17f * h))
    }
}
