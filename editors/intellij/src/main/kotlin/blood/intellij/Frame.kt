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

/** The 32 words the native surface writes after each step. */
class Header(private val words: IntArray) {
    val abi get() = words[0]
    val quads get() = words[2]
    val runs get() = words[5]
    val clips get() = words[9]
    val textBytes get() = words[10]
    /** Triangles, icons, strokes and images, which this painter does not draw. */
    val undrawn get() = words[3] + words[4] + words[7] + words[8]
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

        const val RECT = 0
        const val VIBRANCY = 1
        const val GLOW = 4
        const val GRADIENT = 5

        fun read(header: Header, quads: ByteBuffer, runs: ByteBuffer, clips: ByteBuffer, text: ByteBuffer): Frame {
            listOf(quads, runs, clips).forEach { it.order(ByteOrder.LITTLE_ENDIAN) }
            val slots = List(header.clips) { clips.clip(it * CLIP) }
            val shapes = List(header.quads) { quads.quad(it * QUAD, slots) } + List(header.runs) { runs.run(it * RUN, slots, text) }
            // The sort is stable: inside a band, boxes stay under text and both keep their order.
            return Frame(shapes.filterNotNull().sortedWith(compareBy({ it.overlay }, { it.band })), header)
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
            val bytes = ByteArray(getInt(at + 36))
            text.get(getInt(at + 32), bytes)
            val (x, y, w, h) = box(at)
            val rgba = List(4) { get(at + 44 + it).toInt() and 0xff }
            return Run(
                clip, align and 128 != 0, if (banded) getInt(at + 20) and 0xff else 0,
                Box(x + getFloat(at + 48), y + getFloat(at + 52), w, h), String(bytes, Charsets.UTF_8),
                (getShort(at + 40).toInt() and 0xffff) / 16f, get(at + 42).toInt() and 0xff, align and 3,
                argb(rgba[3], rgba[0], rgba[1], rgba[2]),
            )
        }

        private fun ByteBuffer.box(at: Int) = Box(getFloat(at), getFloat(at + 4), getFloat(at + 8), getFloat(at + 12))

        // All zeros means no clip; a clip without area hides what it holds.
        private fun ByteBuffer.inlineClip(at: Int) =
            box(at).takeIf { it != Box(0f, 0f, 0f, 0f) }?.let { Clip(it, Radii(0f, 0f, 0f, 0f)) }

        private fun ByteBuffer.clip(at: Int) =
            Clip(box(at), Radii(getFloat(at + 16), getFloat(at + 20), getFloat(at + 24), getFloat(at + 28)))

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
