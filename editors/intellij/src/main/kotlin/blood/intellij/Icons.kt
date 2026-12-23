package blood.intellij

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SegmentAllocator
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BOOLEAN
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_DOUBLE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

/** SF Symbols and file icons, drawn by AppKit as pkg/ui/mac/metal_mac.m does. Use on the UI thread. */
object Icons {
    private data class Key(val kind: Int, val name: String, val size: Float, val weight: Int, val multicolor: Boolean, val w: Int, val h: Int, val scale: Float)

    private val drawn = object : LinkedHashMap<Key, Image?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Key, Image?>) = size > 512
    }

    /** The icon in [w] by [h] device pixels, or null when macOS has none of that name. */
    fun image(icon: Icon, w: Int, h: Int, scale: Float): Image? {
        val key = Key(icon.kind, icon.name, icon.size, icon.weight, icon.multicolor, w, h, scale)
        if (key !in drawn) drawn[key] = if (icon.kind == Frame.FILE) file(key) else symbol(key)
        return drawn[key]
    }

    private fun symbol(key: Key): Image? = pool { arena ->
        val base = objects("NSImage", "imageWithSystemSymbolName:accessibilityDescription:", string(arena, key.name), MemorySegment.NULL)
        if (base == MemorySegment.NULL) return@pool null
        val points = if (key.size > 0) key.size.toDouble() else key.h / key.scale * 0.82
        val weight = when (key.weight) { 0 -> "NSFontWeightRegular"; 1 -> "NSFontWeightMedium"; 2 -> "NSFontWeightSemibold"; else -> "NSFontWeightBold" }
        var style = send(ADDRESS, JAVA_DOUBLE, JAVA_DOUBLE).invokeWithArguments(
            type("NSImageSymbolConfiguration"), selector("configurationWithPointSize:weight:"), points,
            appKit.findOrThrow(weight).reinterpret(8).get(JAVA_DOUBLE, 0),
        ) as MemorySegment
        if (key.multicolor) {
            style = objects(style, "configurationByApplyingConfiguration:", objects("NSImageSymbolConfiguration", "configurationPreferringMulticolor"))
        }
        val image = objects(base, "imageWithSymbolConfiguration:", style).takeIf { it != MemorySegment.NULL } ?: base
        val size = send(SIZE).invokeWithArguments(arena as SegmentAllocator, image, selector("size")) as MemorySegment
        val width = size.get(JAVA_DOUBLE, 0)
        val height = size.get(JAVA_DOUBLE, 8)
        if (!(width > 0 && height > 0)) return@pool null
        var fit = minOf(key.w * 0.92 / width, key.h * 0.92 / height)
        if (key.size > 0) fit = minOf(fit, key.scale.toDouble())
        centered(raster(arena, image, key.w, key.h, width * fit, height * fit), key.w, key.h)
    }

    private fun file(key: Key): Image? = pool { arena ->
        val space = objects("NSWorkspace", "sharedWorkspace")
        val path = if ("/" in key.name) Path.of(key.name) else null
        val icon = if (path != null && Files.exists(path)) {
            val real = if (key.name.endsWith(".app", ignoreCase = true)) path.toRealPath() else path
            objects(space, "iconForFile:", string(arena, real.toString()))
        } else {
            val type = when {
                key.name == "folder" -> objects("UTType", "typeWithIdentifier:", string(arena, "public.folder"))
                path != null || key.name.isEmpty() -> MemorySegment.NULL
                else -> objects("UTType", "typeWithFilenameExtension:", string(arena, key.name))
            }
            val known = if (type != MemorySegment.NULL) type else objects("UTType", "typeWithIdentifier:", string(arena, "public.data"))
            objects(space, "iconForContentType:", known)
        }
        image(raster(arena, icon, key.w, key.h, key.w.toDouble(), key.h.toDouble()), key.w, key.h)
    }

    /** Draws [image], [width] by [height] pixels large, in the middle of a [w] by [h] bitmap. */
    private fun raster(arena: Arena, image: MemorySegment, w: Int, h: Int, width: Double, height: Double): ByteArray {
        val pixels = arena.allocate(w * h * 4L, 16)
        val colors = colorSpace.invokeWithArguments(graphics.findOrThrow("kCGColorSpaceSRGB").reinterpret(8).get(ADDRESS, 0)) as MemorySegment
        val context = newContext.invokeWithArguments(pixels, w.toLong(), h.toLong(), 8L, w * 4L, colors, BGRA) as MemorySegment
        val canvas = send(ADDRESS, ADDRESS, JAVA_BOOLEAN)
            .invokeWithArguments(type("NSGraphicsContext"), selector("graphicsContextWithCGContext:flipped:"), context, false) as MemorySegment
        objects("NSGraphicsContext", "saveGraphicsState")
        objects("NSGraphicsContext", "setCurrentContext:", canvas)
        send(null, RECT, RECT, JAVA_LONG, JAVA_DOUBLE).invokeWithArguments(
            image, selector("drawInRect:fromRect:operation:fraction:"),
            rect(arena, (w - width) / 2, (h - height) / 2, width, height), rect(arena, 0.0, 0.0, 0.0, 0.0), SOURCE_OVER, 1.0,
        )
        objects("NSGraphicsContext", "restoreGraphicsState")
        release("CGContextRelease").invokeWithArguments(context)
        release("CGColorSpaceRelease").invokeWithArguments(colors)
        return pixels.toArray(JAVA_BYTE)
    }

    /** Symbols carry uneven margins, so the inked part is what gets centered. */
    private fun centered(pixels: ByteArray, w: Int, h: Int): Image {
        val inked = (0 until w * h).filter { pixels[it * 4 + 3].toInt() and 0xff > 16 }
        if (inked.isEmpty()) return image(pixels, w, h)
        val dx = (w - 1 - inked.minOf { it % w } - inked.maxOf { it % w }) / 2
        val dy = (h - 1 - inked.first() / w - inked.last() / w) / 2
        val moved = ByteArray(pixels.size)
        for (i in 0 until w * h) {
            val x = i % w + dx
            val y = i / w + dy
            if (x in 0 until w && y in 0 until h) pixels.copyInto(moved, (y * w + x) * 4, i * 4, i * 4 + 4)
        }
        return image(moved, w, h)
    }

    private fun image(pixels: ByteArray, w: Int, h: Int) =
        Image.makeRaster(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL, ColorSpace.sRGB), pixels, w * 4)

    private const val BGRA = (2 shl 12) or 2 // kCGBitmapByteOrder32Little | kCGImageAlphaPremultipliedFirst
    private const val SOURCE_OVER = 2L // NSCompositingOperationSourceOver
    private val SIZE = MemoryLayout.structLayout(JAVA_DOUBLE, JAVA_DOUBLE)
    private val RECT = MemoryLayout.structLayout(JAVA_DOUBLE, JAVA_DOUBLE, JAVA_DOUBLE, JAVA_DOUBLE)

    private val linker = Linker.nativeLinker()
    private val objc = SymbolLookup.libraryLookup("/usr/lib/libobjc.A.dylib", Arena.global())
    private val appKit = SymbolLookup.libraryLookup("/System/Library/Frameworks/AppKit.framework/AppKit", Arena.global())
    private val graphics = SymbolLookup.libraryLookup("/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics", Arena.global())
    private val named = linker.downcallHandle(objc.findOrThrow("objc_getClass"), FunctionDescriptor.of(ADDRESS, ADDRESS))
    private val registered = linker.downcallHandle(objc.findOrThrow("sel_registerName"), FunctionDescriptor.of(ADDRESS, ADDRESS))
    private val push = linker.downcallHandle(objc.findOrThrow("objc_autoreleasePoolPush"), FunctionDescriptor.of(ADDRESS))
    private val pop = linker.downcallHandle(objc.findOrThrow("objc_autoreleasePoolPop"), FunctionDescriptor.ofVoid(ADDRESS))
    private val colorSpace = linker.downcallHandle(graphics.findOrThrow("CGColorSpaceCreateWithName"), FunctionDescriptor.of(ADDRESS, ADDRESS))
    private val newContext = linker.downcallHandle(
        graphics.findOrThrow("CGBitmapContextCreate"),
        FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_INT),
    )

    private fun release(name: String) = linker.downcallHandle(graphics.findOrThrow(name), FunctionDescriptor.ofVoid(ADDRESS))

    private fun <T> pool(body: (Arena) -> T): T = Arena.ofConfined().use { arena ->
        val pool = push.invokeWithArguments() as MemorySegment
        try { body(arena) } finally { pop.invokeWithArguments(pool) }
    }

    private fun type(name: String) = Arena.ofConfined().use { named.invokeWithArguments(it.allocateFrom(name)) as MemorySegment }

    private fun selector(name: String) = Arena.ofConfined().use { registered.invokeWithArguments(it.allocateFrom(name)) as MemorySegment }

    /** objc_msgSend for a method with these types, after the receiver and the selector. */
    private fun send(result: MemoryLayout?, vararg args: MemoryLayout) = objc.findOrThrow("objc_msgSend").let {
        val all = arrayOf<MemoryLayout>(ADDRESS, ADDRESS, *args)
        linker.downcallHandle(it, if (result == null) FunctionDescriptor.ofVoid(*all) else FunctionDescriptor.of(result, *all))
    }

    /** Sends a message whose arguments and result are all objects. */
    private fun objects(to: MemorySegment, message: String, vararg args: MemorySegment) =
        send(ADDRESS, *Array(args.size) { ADDRESS }).invokeWithArguments(to, selector(message), *args) as MemorySegment

    private fun objects(to: String, message: String, vararg args: MemorySegment) = objects(type(to), message, *args)

    private fun string(arena: Arena, text: String) = objects("NSString", "stringWithUTF8String:", arena.allocateFrom(text))

    private fun rect(arena: Arena, vararg values: Double) = arena.allocate(RECT).also { it.copyFrom(MemorySegment.ofArray(values)) }
}
