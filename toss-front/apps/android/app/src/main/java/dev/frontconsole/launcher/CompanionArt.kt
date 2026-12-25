package dev.frontconsole.launcher

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/** A small floating companion, drawn in a square 240-unit coordinate space. */
@Composable
internal fun CompanionArt(modifier: Modifier = Modifier) {
    Canvas(modifier.semantics { contentDescription = "웃으며 손을 흔드는 하늘색 곰" }) {
        val unit = size.minDimension / 240f
        if (unit <= 0f) return@Canvas
        translate(center.x - unit * 120f, center.y - unit * 120f) {
            scale(unit, unit, Offset.Zero) {
                oval(120f, 224f, 65f, 8f, Brush.radialGradient(
                    listOf(Color(0x33234586), Color(0x00234586)), Offset(120f, 224f), 65f))

                sparkle(31f, 54f, 12f, Color(0xFF89D8FF), Color(0xFF3386FF))
                sparkle(202f, 38f, 16f, Color(0xFFFFEA8E), Color(0xFFFFAC21))
                sparkle(43f, 188f, 9f, Color(0xFFFFEB92), Color(0xFFFFB528))
                drawCircle(Color(0xFF93D8FF), 3.5f, Offset(186f, 181f))
                drawCircle(Color(0xFFFFCC53), 3f, Offset(23f, 124f))

                // Feet and the outstretched paw sit behind the body.
                rotate(50f, Offset(62f, 161f)) { bluePuff(62f, 161f, 13f, 27f) }
                rotate(-30f, Offset(92f, 189f)) { bluePuff(92f, 189f, 17f, 22f) }
                rotate(28f, Offset(147f, 187f)) { bluePuff(147f, 187f, 17f, 21f) }
                bluePuff(118f, 161f, 45f, 38f)
                oval(116f, 172f, 26f, 22f, Brush.verticalGradient(
                    listOf(Color(0xFF92CBFF), Color(0xFFEFFBFF), Color(0xFFB6E7FF)), 150f, 194f))
                oval(116f, 148f, 48f, 23f, Brush.radialGradient(
                    listOf(Color(0x991045B9), Color(0x001045B9)), Offset(116f, 148f), 48f))

                rotate(-7f, Offset(116f, 102f)) {
                    for (x in listOf(60f, 172f)) {
                        bluePuff(x, 52f, 24f, 24f)
                        oval(x, 53f, 14f, 14f, Brush.verticalGradient(
                            listOf(Color(0xFF2973DB), Color(0xFF9BDEFF)), 39f, 67f))
                    }

                    // The visor is inset slightly toward the left, away from the waving paw.
                    val shell = Path().apply {
                        moveTo(116f, 36f)
                        cubicTo(171f, 36f, 193f, 58f, 193f, 103f)
                        cubicTo(193f, 145f, 161f, 157f, 116f, 157f)
                        cubicTo(71f, 157f, 39f, 145f, 39f, 103f)
                        cubicTo(39f, 58f, 61f, 36f, 116f, 36f)
                        close()
                    }
                    drawPath(shell, Brush.radialGradient(
                        0f to Color(0xFFC4F2FF), .4f to Color(0xFF76CCFF),
                        .76f to Color(0xFF439FFF), .94f to Color(0xFF2779ED),
                        1f to Color(0xFF56ADFF), center = Offset(87f, 52f), radius = 118f))
                    val visor = Path().apply {
                        moveTo(112f, 60f)
                        cubicTo(153f, 60f, 176f, 71f, 176f, 105f)
                        cubicTo(176f, 133f, 150f, 144f, 112f, 144f)
                        cubicTo(74f, 144f, 50f, 133f, 50f, 105f)
                        cubicTo(50f, 71f, 71f, 60f, 112f, 60f)
                        close()
                    }
                    drawPath(visor, Brush.verticalGradient(
                        listOf(Color(0x664686CE), Color(0x5590DDFF)), 60f, 144f), style = Stroke(4f))
                    drawPath(visor, Brush.radialGradient(
                        0f to Color.White, .67f to Color(0xFFF5FCFF), 1f to Color(0xFFBCE3FF),
                        center = Offset(97f, 87f), radius = 82f))
                    val glint = Path().apply {
                        moveTo(69f, 56f)
                        cubicTo(75f, 49f, 88f, 46f, 96f, 46f)
                    }
                    drawPath(glint, Color.White.copy(alpha = .55f), style = Stroke(5f, cap = StrokeCap.Round))

                    for (x in listOf(86f, 139f)) {
                        oval(x, 99f, 6.5f, 9f, Brush.verticalGradient(
                            listOf(Color(0xFF142B51), Color(0xFF355781)), 90f, 108f))
                        drawCircle(Color.White, 2f, Offset(x - 1.6f, 95f))
                        val cheek = if (x < 112f) 74f else 151f
                        oval(cheek, 115f, 11f, 6f, Brush.radialGradient(
                            listOf(Color(0xFFFFA9A5), Color(0x00FFABA8)), Offset(cheek, 115f), 11f))
                    }
                    val smile = Path().apply {
                        moveTo(103f, 111f)
                        cubicTo(107f, 120f, 118f, 120f, 122f, 111f)
                    }
                    drawPath(smile, Color(0xFF233F63), style = Stroke(4.5f, cap = StrokeCap.Round))
                }

                rotate(37f, Offset(181f, 144f)) {
                    bluePuff(181f, 144f, 16f, 29f)
                    bluePuff(182f, 128f, 18f, 19f)
                    bluePuff(165f, 134f, 7f, 9f)
                    drawCircle(Color(0xFFABE6FF), 7f, Offset(182f, 129f))
                }
            }
        }
    }
}

private fun DrawScope.oval(x: Float, y: Float, rx: Float, ry: Float, brush: Brush) {
    val at = Offset(x, y)
    scale(1f, ry / rx, at) { drawCircle(brush, rx, at) }
}

private fun DrawScope.bluePuff(x: Float, y: Float, rx: Float, ry: Float) {
    oval(x, y, rx, ry, Brush.radialGradient(
        0f to Color(0xFFAEEBFF), .53f to Color(0xFF60BFFF),
        .89f to Color(0xFF2B81F7), 1f to Color(0xFF67BCFF),
        center = Offset(x - rx * .32f, y - rx * .44f), radius = rx * 1.52f))
}

private fun DrawScope.sparkle(x: Float, y: Float, r: Float, light: Color, deep: Color) {
    translate(x, y) {
        scale(r, r, Offset.Zero) {
            val star = Path().apply {
                moveTo(0f, -1f)
                cubicTo(.18f, -.38f, .25f, -.21f, .85f, 0f)
                cubicTo(.25f, .21f, .18f, .38f, 0f, 1f)
                cubicTo(-.18f, .38f, -.25f, .21f, -.85f, 0f)
                cubicTo(-.25f, -.21f, -.18f, -.38f, 0f, -1f)
                close()
            }
            drawPath(star, Brush.verticalGradient(listOf(light, deep), -1f, .7f))
        }
    }
}
