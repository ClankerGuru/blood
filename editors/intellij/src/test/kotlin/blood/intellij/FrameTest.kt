package blood.intellij

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals

class FrameTest {
    private fun bytes(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    private fun ByteBuffer.half(at: Int, value: Float) { putShort(at, java.lang.Float.floatToFloat16(value)) }
    private fun header(quads: Int = 0, runs: Int = 0, clips: Int = 0) =
        Header(IntArray(32).also { it[0] = 2; it[2] = quads; it[5] = runs; it[9] = clips })

    @Test fun `a color arrives linear and premultiplied and leaves as sRGB`() {
        val quads = bytes(80)
        // Half-transparent red: linear 1.0 times alpha 0.5.
        quads.half(56, 0.5f); quads.half(62, 0.5f)
        val quad = Frame.read(header(quads = 1), quads, bytes(0), bytes(0), bytes(0)).shapes.single() as Quad
        assertEquals(0x80ff0000.toInt(), quad.fill)
        assertEquals(null, quad.clip)
    }

    @Test fun `overlay covers base and a higher band covers a lower one`() {
        val quads = bytes(240)
        quads.putInt(36, 4)
        quads.putInt(80 + 36, 2 shl 8)
        val shapes = Frame.read(header(quads = 3), quads, bytes(0), bytes(0), bytes(0)).shapes
        assertEquals(listOf(false to 0, false to 2, true to 0), shapes.map { it.overlay to it.band })
    }

    @Test fun `a box with a missing clip slot is dropped`() {
        val quads = bytes(160)
        quads.putInt(36, 32)
        quads.putInt(80 + 36, 32 or (1 shl 16))
        val clips = bytes(32).putFloat(8, 10f).putFloat(12, 20f).putFloat(16, 3f)
        val shapes = Frame.read(header(quads = 2, clips = 1), quads, bytes(0), clips, bytes(0)).shapes
        assertEquals(listOf(Clip(Box(0f, 0f, 10f, 20f), Radii(3f, 0f, 0f, 0f))), shapes.map { it.clip })
    }

    @Test fun `a run takes its text from the shared bytes and moves by its shift`() {
        val text = "xxhé".toByteArray()
        val runs = bytes(64).putFloat(0, 5f).putInt(32, 2).putInt(36, 3).putShort(40, 208).putFloat(48, 1.5f)
        runs.put(43, 1).put(44, 0x11).put(47, 0xff.toByte())
        val run = Frame.read(header(runs = 1), bytes(0), runs, bytes(0), ByteBuffer.wrap(text)).shapes.single() as Run
        assertEquals("hé", run.text)
        assertEquals(6.5f, run.box.x)
        assertEquals(13f, run.size)
        assertEquals(1, run.align)
        assertEquals(0xff110000.toInt(), run.color)
    }
}
