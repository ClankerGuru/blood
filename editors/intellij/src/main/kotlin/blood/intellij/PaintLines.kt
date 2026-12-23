package blood.intellij

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.VertexMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import kotlin.math.PI
import kotlin.math.ceil

internal fun DrawScope.line(l: Line) {
    val whole = PathMeasure().apply { setPath(l.path(), false) }
    val from = l.from * whole.length
    val to = l.to * whole.length
    if (!(l.width > 0 && to >= from && whole.length > 0)) return
    fun part(a: Float, b: Float) = Path().also { whole.getSegment(a, b, it, true) }
    val color = Color(l.color)
    if (l.feather <= 0.01f && l.dash == 0f) {
        val cap = if (l.round) StrokeCap.Round else StrokeCap.Butt
        // A round line of no length is still a dot; a path of no length draws nothing.
        if (to - from < 1e-3f) { if (l.round) drawCircle(color, l.width / 2, whole.getPosition(from)) } else drawPath(part(from, to), color, style = Stroke(l.width, cap = cap))
        return
    }
    // How strongly the point at a distance along the line shows: it fades in, squared, over the feather.
    fun fade(at: Float) = if (l.feather <= 0.01f) 1f else ((at - from) * density / l.feather).coerceIn(0f, 1f).let { it * it }
    fun ink(at: Float) = color.copy(alpha = color.alpha * fade(at))
    // Dashes count from the start of the whole line, not of the part that shows.
    fun dashes(at: Float) = if (l.dash == 0f) null else
        PathEffect.dashPathEffect(floatArrayOf(l.duty * l.dash, ((1 - l.duty) * l.dash).coerceAtLeast(1e-3f)), at % l.dash)
    // In a layer where each piece replaces what is under it, pieces can overlap without doubling.
    drawIntoCanvas { it.saveLayer(whole.bounds(l.width), Paint()) }
    val solid = if (l.feather <= 0.01f) from else (from + l.feather / density).coerceAtMost(to)
    val steps = ceil((solid - from) / 2).toInt()
    for (i in 0 until steps) {
        val a = from + (solid - from) * i / steps
        val b = from + (solid - from) * (i + 1) / steps
        drawPath(part(a, (b + 0.5f).coerceAtMost(to)), ink((a + b) / 2), style = Stroke(l.width, pathEffect = dashes(a)), blendMode = BlendMode.Src)
    }
    if (to > solid) drawPath(part(solid, to), ink(to), style = Stroke(l.width, pathEffect = dashes(solid)), blendMode = BlendMode.Src)
    if (l.round) for (end in listOf(from, to)) {
        val drawn = l.dash == 0f || end % l.dash <= l.duty * l.dash
        if (drawn && fade(end) > 0) drawCircle(ink(end), l.width / 2, whole.getPosition(end), blendMode = BlendMode.Src)
    }
    drawIntoCanvas { it.restore() }
}

private fun Line.path() = Path().apply {
    val (x0, y0, x1, y1, x2, y2) = points
    if (kind != Frame.ARC) {
        moveTo(x0, y0)
        quadraticTo(x1, y1, x2, y2)
        return@apply
    }
    val circle = Rect(Offset(x0, y0), x2)
    val start = x1 * 180 / PI.toFloat()
    val sweep = ((y1 - x1) * 180 / PI.toFloat()).coerceIn(-360f, 360f)
    // In halves: one arc of a full turn would end where it began and draw nothing.
    arcTo(circle, start, sweep / 2, true)
    arcTo(circle, start + sweep / 2, sweep / 2, false)
}

private operator fun List<Float>.component6() = this[5]

private fun PathMeasure.bounds(margin: Float): Rect =
    Path().also { getSegment(0f, length, it, true) }.getBounds().inflate(margin)

internal fun DrawScope.triangle(t: Triangle) {
    val corners = t.points.chunked(2) { (x, y) -> Offset(x, y) }
    val outline = Path().apply { moveTo(corners[0].x, corners[0].y); lineTo(corners[1].x, corners[1].y); lineTo(corners[2].x, corners[2].y); close() }
    if (!t.sharp && t.colors.distinct().size == 1) return drawPath(outline, Color(t.colors[0]))
    val vertices = Vertices(VertexMode.Triangles, corners, corners, t.colors.map(::Color), listOf(0, 1, 2))
    fun fill() = drawIntoCanvas { it.drawVertices(vertices, BlendMode.Modulate, Paint().apply { color = Color.White }) }
    if (t.sharp) fill() else clipPath(outline) { fill() }
}
