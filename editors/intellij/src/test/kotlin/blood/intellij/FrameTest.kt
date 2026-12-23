package blood.intellij

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals

class FrameTest {
    private fun bytes(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    private fun ByteBuffer.half(at: Int, value: Float) { putShort(at, java.lang.Float.floatToFloat16(value)) }
    private val none = bytes(0)

    private fun shapes(
        quads: ByteBuffer = none, runs: ByteBuffer = none, clips: ByteBuffer = none, text: ByteBuffer = none,
        triangles: ByteBuffer = none, icons: ByteBuffer = none, lines: ByteBuffer = none, images: ByteBuffer = none,
    ): List<Shape> {
        val words = IntArray(32)
        words[0] = 2; words[2] = quads.capacity() / 80; words[3] = triangles.capacity() / 64; words[4] = icons.capacity() / 48
        words[5] = runs.capacity() / 64; words[7] = lines.capacity() / 64; words[8] = images.capacity() / 64
        words[9] = clips.capacity() / 32; words[10] = text.capacity()
        return Frame.read(Header(words), Planes(quads, runs, clips, text, triangles, icons, lines, images)).shapes
    }

    @Test fun `a color arrives linear and premultiplied and leaves as sRGB`() {
        val quads = bytes(80)
        // Half-transparent red: linear 1.0 times alpha 0.5.
        quads.half(56, 0.5f); quads.half(62, 0.5f)
        val quad = shapes(quads).single() as Quad
        assertEquals(0x80ff0000.toInt(), quad.fill)
        assertEquals(null, quad.clip)
    }

    @Test fun `overlay covers base and a higher band covers a lower one`() {
        val quads = bytes(240)
        quads.putInt(36, 4)
        quads.putInt(80 + 36, 2 shl 8)
        val shapes = shapes(quads)
        assertEquals(listOf(false to 0, false to 2, true to 0), shapes.map { it.overlay to it.band })
    }

    @Test fun `a box with a missing clip slot is dropped`() {
        val quads = bytes(160)
        quads.putInt(36, 32)
        quads.putInt(80 + 36, 32 or (1 shl 16))
        val clips = bytes(32).putFloat(8, 10f).putFloat(12, 20f).putFloat(16, 3f)
        val shapes = shapes(quads, clips = clips)
        assertEquals(listOf(Clip(Box(0f, 0f, 10f, 20f), Radii(3f, 0f, 0f, 0f))), shapes.map { it.clip })
    }

    @Test fun `a run takes its text from the shared bytes and moves by its shift`() {
        val text = "xxhé".toByteArray()
        val runs = bytes(64).putFloat(0, 5f).putInt(32, 2).putInt(36, 3).putShort(40, 208).putFloat(48, 1.5f)
        runs.put(43, 1).put(44, 0x11).put(47, 0xff.toByte())
        val run = shapes(runs = runs, text = ByteBuffer.wrap(text)).single() as Run
        assertEquals("hé", run.text)
        assertEquals(6.5f, run.box.x)
        assertEquals(13f, run.size)
        assertEquals(1, run.align)
        assertEquals(0xff110000.toInt(), run.color)
    }

    @Test fun `within a band the kinds are drawn in the native order`() {
        val icons = bytes(48).put(47, 1)
        val open = bytes(64).putInt(48, -1)
        val drawn = shapes(bytes(80), bytes(64), triangles = open, icons = icons, lines = open, images = bytes(64))
        assertEquals(listOf("Quad", "Triangle", "Picture", "Line", "Icon", "Run"), drawn.map { it::class.simpleName })
    }

    @Test fun `a dashed line keeps its window, dash and round ends`() {
        val lines = bytes(64).putFloat(16, 30f).putFloat(24, 1.5f).putFloat(28, 30f).putInt(48, -1).putInt(52, 51)
        lines.half(32, 0.25f); lines.half(34, 0.75f); lines.half(38, 6f); lines.half(46, 1f)
        lines.putInt(56, 1 or 16 or 4 or (3 shl 8)).putInt(60, 1)
        val line = shapes(lines = lines).single() as Line
        assertEquals(listOf(3f, 30f, 0.25f, 0.75f, 6f, 0.2f), listOf(line.width, line.length, line.from, line.to, line.dash, line.duty))
        assertEquals(listOf(true, true, 3), listOf(line.round, line.overlay, line.band))
        assertEquals(0xff000000.toInt(), line.color)
    }

    @Test fun `an icon packs its band, kind and weight in two bytes`() {
        val icons = bytes(48).putInt(36, 4).putShort(40, 320)
        icons.put(42, (128 or (5 shl 2)).toByte()).put(43, (0x20 or 8 or 2).toByte()).put(47, 255.toByte())
        val icon = shapes(icons = icons, text = ByteBuffer.wrap("star".toByteArray())).single() as Icon
        assertEquals(listOf<Any>("star", 20f, 2, true, 0x25, true), listOf(icon.name, icon.size, icon.weight, icon.multicolor, icon.band, icon.overlay))
    }
}
