package blood.intellij

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.roundToInt

/** A rectangle in points. */
data class Box(val x: Float, val y: Float, val w: Float, val h: Float)

/** Corner radii in points, clockwise from the top left. */
data class Radii(val tl: Float, val tr: Float, val br: Float, val bl: Float)

data class Clip(val box: Box, val radii: Radii)

/** Something the painter draws. The overlay layer covers the base; a higher band covers a lower. */
sealed interface Shape {
    val clip: Clip?
    val overlay: Boolean
    val band: Int
}

data class Quad(
    override val clip: Clip?, override val overlay: Boolean, override val band: Int,
    val kind: Int, val box: Box, val radii: Radii, val fill: Int,
    /** The border's color, or the far end of a gradient. */
    val second: Int, val border: Float, val shadow: List<Float>,
) : Shape

data class Run(
    override val clip: Clip?, override val overlay: Boolean, override val band: Int,
    val box: Box, val text: String, val size: Float, val face: Int,
    /** 0 left, 1 center, 2 right. */
    val align: Int, val color: Int,
) : Shape

/** A triangle whose corners may differ in color. */
data class Triangle(
    override val clip: Clip?, override val overlay: Boolean, override val band: Int,
    /** x and y of the three corners. */
    val points: List<Float>, val colors: List<Int>,
    /** An edge shared with a neighbor, which smoothing would show as a seam. */
    val sharp: Boolean,
) : Shape

/** A line, curve or arc, drawn from [from] to [to] of its [length]. */
data class Line(
    override val clip: Clip?, override val overlay: Boolean, override val band: Int,
    val kind: Int,
    /** Start, control and end point; for an arc its center, both angles and the radius. */
    val points: List<Float>,
    val width: Float, val length: Float, val from: Float, val to: Float,
    /** Device pixels over which the start fades in. */
    val feather: Float,
    /** The length of a dash and its gap, or 0, and the share of it that is dash. */
    val dash: Float, val duty: Float, val round: Boolean, val color: Int,
) : Shape

data class Icon(
    override val clip: Clip?, override val overlay: Boolean, override val band: Int,
    val box: Box, val kind: Int, val name: String,
    /** The symbol's size in points, or 0 to fill the box. */
    val size: Float, val weight: Int, val multicolor: Boolean, val color: Int,
) : Shape

data class Picture(
    override val clip: Clip?, override val overlay: Boolean, override val band: Int,
    val box: Box, val uv: Box, val tint: Int, val image: Int,
) : Shape

/** The records of one frame. */
class Planes(
    val quads: ByteBuffer, val runs: ByteBuffer, val clips: ByteBuffer, val text: ByteBuffer,
    val triangles: ByteBuffer, val icons: ByteBuffer, val lines: ByteBuffer, val images: ByteBuffer,
)

/** The 32 words the native surface writes after each step. */
class Header(private val words: IntArray) {
    val abi get() = words[0]
    val quads get() = words[2]
    val triangles get() = words[3]
    val icons get() = words[4]
    val runs get() = words[5]
    val lines get() = words[7]
    val images get() = words[8]
    val clips get() = words[9]
    val textBytes get() = words[10]
    val animating get() = words[1] and 4 != 0
    /** When a waiting view next wants a step, on the clock the steps were given. */
    val deadline get() = if (words[1] and 8 == 0) null else
        (words[16].toLong() and 0xffffffffL) or (words[17].toLong() shl 32)
}

/** One frame in paint order. The record layouts are those of pkg/ui/gpu/abi.blood. */
class Frame(val shapes: List<Shape>, val header: Header) {
    companion object {
        const val ABI = 2
        const val HEADER_WORDS = 32
        const val QUAD = 80
        const val RUN = 64
        const val CLIP = 32
        const val TRIANGLE = 64
        const val ICON = 48
        const val LINE = 64
        const val IMAGE = 64

        const val RECT = 0
        const val VIBRANCY = 1
        const val GLOW = 4
        const val GRADIENT = 5

        const val ARC = 2

        const val SYMBOL = 0
        const val FILE = 1
        const val EMOJI = 2

        fun read(header: Header, planes: Planes): Frame = with(planes) {
            listOf(quads, runs, clips, triangles, icons, lines, images).forEach { it.order(ByteOrder.LITTLE_ENDIAN) }
            val slots = List(header.clips) { clips.clip(it * CLIP) }
            // The order inside a band. The sort is stable, so each kind also keeps its own.
            val shapes = List(header.quads) { quads.quad(it * QUAD, slots) } +
                List(header.triangles) { triangles.triangle(it * TRIANGLE, slots) } +
                List(header.images) { images.picture(it * IMAGE, slots) } +
                List(header.lines) { lines.line(it * LINE, slots) } +
                List(header.icons) { icons.icon(it * ICON, slots, text) } +
                List(header.runs) { runs.run(it * RUN, slots, text) }
            Frame(shapes.filterNotNull().sortedWith(compareBy({ it.overlay }, { it.band })), header)
        }

        /** The clip in slot [slot], none for -1; a slot the frame does not have hides the shape. */
        private inline fun <T> clipped(slot: Int, slots: List<Clip>, shape: (Clip?) -> T): T? =
            if (slot == -1) shape(null) else slots.getOrNull(slot)?.let(shape)

        private fun ByteBuffer.floats(at: Int, count: Int) = List(count) { getFloat(at + 4 * it) }

        private fun ByteBuffer.triangle(at: Int, slots: List<Clip>): Triangle? = clipped(getInt(at + 48), slots) { clip ->
            val flags = getInt(at + 52)
            Triangle(clip, flags and 4 != 0, flags ushr 8 and 0xff, floats(at, 6), List(3) { color(at + 24 + 8 * it) }, flags and 56 != 0)
        }

        private fun ByteBuffer.line(at: Int, slots: List<Clip>): Line? = clipped(getInt(at + 48), slots) { clip ->
            val flags = getInt(at + 56)
            Line(
                clip, flags and 4 != 0, flags ushr 8 and 0xff, getInt(at + 60), floats(at, 6),
                2 * getFloat(at + 24), getFloat(at + 28), half(at + 32), half(at + 34), half(at + 36),
                if (flags and 16 != 0 && half(at + 38) > 0.01f) half(at + 38) else 0f, getInt(at + 52) / 255f,
                flags and 1 != 0, color(at + 40),
            )
        }

        private fun ByteBuffer.picture(at: Int, slots: List<Clip>): Picture? {
            val flags = getInt(at + 60)
            val clip = if (flags and 32 != 0) slots.getOrNull(flags ushr 16) ?: return null else inlineClip(at + 16)
            val (u0, v0, u1, v1) = floats(at + 32, 4)
            return Picture(clip, flags and 4 != 0, flags ushr 8 and 0xff, box(at), Box(u0, v0, u1 - u0, v1 - v0), color(at + 48), getInt(at + 56))
        }

        private fun ByteBuffer.icon(at: Int, slots: List<Clip>, text: ByteBuffer): Icon? {
            val kind = get(at + 42).toInt() and 0xff
            val weight = get(at + 43).toInt() and 0xff
            if (kind and 3 > EMOJI || get(at + 47).toInt() == 0) return null
            val slot = getInt(at + 16)
            val clip = when {
                kind and 64 == 0 -> inlineClip(at + 16)
                slot == -1 -> null
                else -> slots.getOrNull(slot) ?: return null
            }
            return Icon(
                clip, kind and 128 != 0, (kind ushr 2 and 15) or (weight and 0xf0), box(at), kind and 3,
                text.string(getInt(at + 32), getInt(at + 36)), (getShort(at + 40).toInt() and 0xffff) / 16f,
                weight and 7, weight and 8 != 0, rgba(at + 44),
            )
        }

        private fun ByteBuffer.quad(at: Int, slots: List<Clip>): Quad? {
            val flags = getInt(at + 36)
            // Bit 5 names a clip slot; a slot the frame does not have hides the box.
            val clip = if (flags and 32 != 0) slots.getOrNull(flags ushr 16) ?: return null else inlineClip(at + 16)
            return Quad(
                clip, flags and 4 != 0, flags ushr 8 and 0xff, getInt(at + 32), box(at),
                Radii(half(at + 40), half(at + 42), half(at + 44), half(at + 46)),
                color(at + 56), color(at + 64), half(at + 48), List(4) { half(at + 72 + 2 * it) },
            )
        }

        private fun ByteBuffer.run(at: Int, slots: List<Clip>, text: ByteBuffer): Run? {
            val align = get(at + 43).toInt() and 0xff
            val indexed = align and 64 != 0
            val banded = indexed && align and 8 != 0
            val slot = getInt(at + 16)
            val clip = when {
                !indexed -> inlineClip(at + 16)
                slot == -1 -> null
                else -> slots.getOrNull(slot) ?: return null
            }
            val (x, y, w, h) = box(at)
            return Run(
                clip, align and 128 != 0, if (banded) getInt(at + 20) and 0xff else 0,
                Box(x + getFloat(at + 48), y + getFloat(at + 52), w, h), text.string(getInt(at + 32), getInt(at + 36)),
                (getShort(at + 40).toInt() and 0xffff) / 16f, get(at + 42).toInt() and 0xff, align and 3,
                rgba(at + 44),
            )
        }

        private fun ByteBuffer.box(at: Int) = Box(getFloat(at), getFloat(at + 4), getFloat(at + 8), getFloat(at + 12))

        // All zeros means no clip; a clip without area hides what it holds.
        private fun ByteBuffer.inlineClip(at: Int) =
            box(at).takeIf { it != Box(0f, 0f, 0f, 0f) }?.let { Clip(it, Radii(0f, 0f, 0f, 0f)) }

        private fun ByteBuffer.clip(at: Int) =
            Clip(box(at), Radii(getFloat(at + 16), getFloat(at + 20), getFloat(at + 24), getFloat(at + 28)))

        private fun ByteBuffer.string(at: Int, size: Int) = ByteArray(size).also { get(at, it) }.toString(Charsets.UTF_8)

        private fun ByteBuffer.rgba(at: Int): Int {
            val (r, g, b, a) = List(4) { get(at + it).toInt() and 0xff }
            return argb(a, r, g, b)
        }

        private fun ByteBuffer.half(at: Int) = java.lang.Float.float16ToFloat(getShort(at))

        /** Colors arrive linear and premultiplied; Compose wants straight sRGB. */
        private fun ByteBuffer.color(at: Int): Int {
            val a = half(at + 6)
            if (!(a > 0f)) return 0
            return argb((a.coerceAtMost(1f) * 255).roundToInt(), srgb(half(at) / a), srgb(half(at + 2) / a), srgb(half(at + 4) / a))
        }

        private fun srgb(linear: Float): Int {
            val c = linear.coerceIn(0f, 1f)
            return ((if (c < 0.0031308f) 12.92f * c else 1.055f * c.pow(1 / 2.4f) - 0.055f) * 255).roundToInt()
        }

        private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
