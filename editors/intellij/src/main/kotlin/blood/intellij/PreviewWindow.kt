package blood.intellij

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLocaleList
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import kotlinx.coroutines.delay
import org.jetbrains.jewel.bridge.addComposeTab
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CircularProgressIndicator
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.Text

class PreviewWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val preview = project.service<Preview>()
        toolWindow.addComposeTab("", isCloseable = false) { PreviewPanel(preview) }
    }
}

@Composable
private fun PreviewPanel(preview: Preview) {
    val colors = JewelTheme.globalColors.text
    val surface = preview.surface
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Text(preview.view?.name ?: "Open a Blood view file: one with fn draw(s: Model, mut v: ui.View<Msg>)")
            if (surface != null) Link("Start over", onClick = preview::startOver)
            if (preview.building) CircularProgressIndicator()
            // Number 0 is no image, which a view may well mean.
            val missing = surface?.frame?.shapes.orEmpty().filterIsInstance<Picture>().count { it.image != 0 && surface?.picture(it.image) == null }
            if (missing > 0) Text("$missing images not drawn: preview_images() names no file for them", color = colors.info)
        }
        if (preview.note.isNotEmpty()) Text(preview.note, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = colors.info)
        val problem = preview.error.ifEmpty { surface?.failure.orEmpty() }
        if (problem.isNotEmpty()) {
            Text(problem, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = colors.error, style = JewelTheme.editorTextStyle, maxLines = 12)
        }
        if (surface != null) SurfaceCanvas(surface) { w, h -> preview.size = w to h }
    }
}

@Composable
private fun SurfaceCanvas(surface: NativeSurface, onSize: (Float, Float) -> Unit) {
    val scale = LocalDensity.current.density
    val focus = remember { FocusRequester() }
    val frame = surface.frame
    // The view says when it next needs a step: at the next refresh, at a time, or not before an event.
    LaunchedEffect(surface, frame) {
        val header = frame?.header ?: return@LaunchedEffect
        val deadline = header.deadline
        when {
            header.animating -> withFrameNanos {}
            deadline != null -> delay(((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1))
            else -> return@LaunchedEffect
        }
        surface.send(Event.TICK)
    }
    Box(
        Modifier.fillMaxSize().background(BACKDROP)
            .onSizeChanged {
                val (w, h) = it.width / scale to it.height / scale
                onSize(w, h)
                surface.send(Event.RESIZE, NativeSurface.points(w), NativeSurface.points(h))
            }
            .focusRequester(focus)
            .onFocusChanged { if (!it.isFocused) surface.send(Event.BLUR) }
            .onKeyEvent { surface.key(it) }
            .focusable()
            .pointerInput(surface, scale) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.first()
                        val x = NativeSurface.points(change.position.x / scale)
                        val y = NativeSurface.points(change.position.y / scale)
                        when (event.type) {
                            PointerEventType.Press -> { focus.requestFocus(); surface.send(Event.DOWN, x, y) }
                            PointerEventType.Release -> surface.send(Event.UP, x, y)
                            PointerEventType.Move, PointerEventType.Enter -> surface.send(Event.MOVE, x, y)
                            PointerEventType.Exit -> surface.send(Event.MOVE, OUTSIDE, OUTSIDE)
                            PointerEventType.Scroll -> surface.send(
                                Event.SCROLL, NativeSurface.points(-change.scrollDelta.x * WHEEL), NativeSurface.points(-change.scrollDelta.y * WHEEL),
                            )
                        }
                        change.consume()
                    }
                }
            },
    ) {
        val fonts = LocalFontFamilyResolver.current
        // Sizes are points; the canvas scales them to the screen.
        val locales = LocalLocaleList.current
        val measurer = remember(fonts, locales) { TextMeasurer(fonts, locales, Density(1f), LayoutDirection.Ltr) }
        Canvas(Modifier.fillMaxSize()) { frame?.let { paint(it, measurer, surface::picture) } }
    }
}

/** Keys travel as AppKit's character codes (`ui.engine.mac_key`), typed characters as text. */
private fun NativeSurface.key(event: KeyEvent): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val mods = (if (event.isMetaPressed) 1 else 0) or (if (event.isShiftPressed) 2 else 0) or
        (if (event.isAltPressed) 4 else 0) or (if (event.isCtrlPressed) 8 else 0)
    val named = KEYS[event.key]
    val typed = event.utf16CodePoint
    when {
        named != null -> send(Event.KEY, named, 0, mods)
        // The IDE keeps its own shortcuts.
        event.isMetaPressed || event.isCtrlPressed -> return false
        typed in 32..0xfffe -> send(Event.TEXT, 0, typed, mods)
        else -> return false
    }
    return true
}

private val KEYS = mapOf(
    Key.Tab to 9, Key.Enter to 13, Key.Escape to 27, Key.Spacebar to 32, Key.Backspace to 127,
    Key.DirectionUp to 63232, Key.DirectionDown to 63233, Key.DirectionLeft to 63234, Key.DirectionRight to 63235,
    Key.Delete to 63272, Key.MoveHome to 63273, Key.MoveEnd to 63275, Key.PageUp to 63276, Key.PageDown to 63277,
)

/** The native surface opens in Blood's dark appearance, so it sits on a dark window. */
private val BACKDROP = Color(0xFF1E1E20)
private const val OUTSIDE = -16
/** Points a wheel notch scrolls. */
private const val WHEEL = 20f
