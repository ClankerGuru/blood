package blood.intellij

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asComposePaint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlin.math.exp
import kotlin.math.roundToInt
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MaskFilter
import org.jetbrains.skia.SamplingMode

/**
 * Paints a frame the way pkg/ui/mac/shaders.metal.inc shades it, with plain round corners for
 * squircles and a flat fill and rim for glass.
 */
fun DrawScope.paint(frame: Frame, measurer: TextMeasurer, pictures: (Int) -> Image?) = scale(density, Offset.Zero) {
    for (shape in frame.shapes) {
        val clip = shape.clip
        if (clip == null) paint(shape, measurer, pictures) else clipPath(outline(clip.box, clip.radii)) { paint(shape, measurer, pictures) }
    }
}

private fun DrawScope.paint(shape: Shape, measurer: TextMeasurer, pictures: (Int) -> Image?) = when (shape) {
    is Quad -> quad(shape)
    is Triangle -> triangle(shape)
    is Picture -> pictures(shape.image)?.let { picture(shape, it) }
    is Line -> line(shape)
    is Icon -> icon(shape, measurer)
    is Run -> run(shape, measurer)
}

private fun DrawScope.quad(q: Quad) {
    val (x, y, w, h) = q.box
    if (!(w > 0 && h > 0)) return
    if (q.kind == Frame.GLOW) return glow(q)
    val outline = outline(q.box, q.radii)
    if (q.kind == Frame.RECT) shadow(q, outline)
    if (q.kind == Frame.GRADIENT) {
        val colors = listOf(Color(q.fill), Color(q.second))
        val down = q.shadow[0] > 0.5f
        drawPath(outline, if (down) Brush.verticalGradient(colors, y, y + h) else Brush.horizontalGradient(colors, x, x + w))
    } else {
        drawPath(outline, Color(q.fill))
    }
    if (q.border <= 0.01f || q.kind == Frame.VIBRANCY) return
    val rim = if (q.kind == Frame.GRADIENT) Color.White.copy(alpha = q.shadow[1].coerceIn(0f, 1f)) else Color(q.second)
    // The border lies inside the box: stroke twice its width and keep the inner half.
    clipPath(outline) { drawPath(outline, SolidColor(rim), style = Stroke(2 * q.border)) }
}

private fun DrawScope.shadow(q: Quad, outline: Path) {
    val (blur, dy, _, alpha) = q.shadow
    if (blur <= 0.01f || alpha <= 0.001f) return
    val soft = org.jetbrains.skia.Paint()
    soft.maskFilter = MaskFilter.makeBlur(FilterBlurMode.NORMAL, blur / 2)
    val paint = soft.asComposePaint()
    paint.color = Color.Black.copy(alpha = alpha.coerceIn(0f, 1f))
    drawIntoCanvas { canvas ->
        canvas.save()
        canvas.translate(0f, dy)
        canvas.drawPath(outline, paint)
        canvas.restore()
    }
}

/** A soft ellipse: a Gaussian from the center that reaches nothing at the edge. */
private fun DrawScope.glow(q: Quad) {
    val (x, y, w, h) = q.box
    val sigma = q.shadow[0].takeIf { it > 0.01f } ?: 0.45f
    val k = 0.5f / (sigma * sigma)
    val edge = exp(-k)
    val stops = Array(17) { i ->
        val r = i / 16f
        val fall = (exp(-k * r * r) - edge) / (1 - edge) * (1 - r * r)
        val color = Color(q.fill)
        r to color.copy(alpha = (color.alpha * fall).coerceIn(0f, 1f))
    }
    val center = Offset(x + w / 2, y + h / 2)
    scale(1f, h / w, center) { drawCircle(Brush.radialGradient(*stops, center = center, radius = w / 2), w / 2, center) }
}

private fun DrawScope.run(r: Run, measurer: TextMeasurer) {
    val (x, y, w, h) = r.box
    if (r.text.isEmpty() || !(w > 0 && h > 0)) return
    val mono = r.face == 4 || r.face == 6
    val weight = when (r.face) { 1 -> 500; 2 -> 600; 3 -> 700; 5 -> 300; else -> 400 }
    val style = TextStyle(Color(r.color), r.size.sp, FontWeight(weight), fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)
    val text = measurer.measure(r.text, style, softWrap = false, maxLines = 1)
    val left = x + r.align * (w - text.size.width) / 2
    val top = y + (h - text.size.height) / 2
    // Whole device pixels keep still text sharp.
    drawText(text, topLeft = Offset(left, (top * density).roundToInt() / density))
}

private fun DrawScope.picture(p: Picture, image: Image) {
    val from = org.jetbrains.skia.Rect.makeXYWH(p.uv.x * image.width, p.uv.y * image.height, p.uv.w * image.width, p.uv.h * image.height)
    image(image, from, p.box, ColorFilter.makeBlend(p.tint, BlendMode.MODULATE))
}

private fun DrawScope.icon(i: Icon, measurer: TextMeasurer) {
    val (x, y, w, h) = i.box
    if (!(w > 0.5f && h > 0.5f)) return
    // Whole device pixels keep an icon as sharp as macOS drew it.
    val box = Box((x * density).roundToInt() / density, (y * density).roundToInt() / density, w, h)
    val alpha = Color(i.color).alpha
    if (i.kind == Frame.EMOJI) {
        val text = measurer.measure(i.name, TextStyle(fontSize = (minOf(w, h) * 0.75f).sp), softWrap = false, maxLines = 1)
        return drawText(text, topLeft = Offset(box.x + (w - text.size.width) / 2, box.y + (h - text.size.height) / 2), alpha = alpha)
    }
    val image = Icons.image(i, (w * density).roundToInt().coerceAtLeast(8), (h * density).roundToInt().coerceAtLeast(8), density) ?: return
    val plain = i.kind == Frame.SYMBOL && !i.multicolor
    val filter = if (plain) ColorFilter.makeBlend(i.color, BlendMode.SRC_IN) else ColorFilter.makeBlend(Color.White.copy(alpha = alpha).toArgb(), BlendMode.MODULATE)
    image(image, org.jetbrains.skia.Rect.makeWH(image.width.toFloat(), image.height.toFloat()), box, filter)
}

private fun DrawScope.image(image: Image, from: org.jetbrains.skia.Rect, to: Box, filter: ColorFilter?) = drawIntoCanvas { canvas ->
    val paint = org.jetbrains.skia.Paint().apply { colorFilter = filter }
    val box = org.jetbrains.skia.Rect.makeXYWH(to.x, to.y, to.w, to.h)
    canvas.skiaCanvas.drawImageRect(image, from, box, SamplingMode.LINEAR, paint, true)
}

private fun outline(box: Box, r: Radii): Path {
    val most = minOf(box.w, box.h).coerceAtLeast(0f) / 2
    fun corner(value: Float) = CornerRadius(value.coerceIn(0f, most))
    val rect = Rect(Offset(box.x, box.y), Size(box.w.coerceAtLeast(0f), box.h.coerceAtLeast(0f)))
    return Path().apply { addRoundRect(RoundRect(rect, corner(r.tl), corner(r.tr), corner(r.br), corner(r.bl))) }
}
