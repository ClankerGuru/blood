package blood.intellij.demo

import blood.intellij.Commands
import blood.intellij.Box
import blood.intellij.Phase
import blood.intellij.Icon
import blood.intellij.Preview
import blood.intellij.Run
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.execution.ui.RunContentManager
import com.intellij.ide.GeneralSettings
import com.intellij.openapi.actionSystem.impl.ActionButtonWithText
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.ui.mac.foundation.Foundation
import com.intellij.ui.mac.foundation.MacUtil
import java.awt.Component
import java.awt.Container
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JList
import javax.swing.JTree
import javax.swing.SwingUtilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Drives a sandbox IDE through the plugin's features, with a picture and a log line for each, then
 * quits. The project holds main.blood (clean, with `greet`) and wrong.blood (one type error);
 * `-PdemoParts` picks the features.
 */
class Demo : ProjectActivity {
    private val out = File(System.getProperty("blood.demo.out")).apply { mkdirs() }
    private val log = File(out, "demo.log").apply { writeText("") }

    override suspend fun execute(project: Project) {
        // Projects the demo itself makes open windows of their own.
        if (!started.compareAndSet(false, true)) return
        Thread {
            Thread.sleep(100_000)
            note("TOO SLOW, the UI thread is at " + Thread.getAllStackTraces().entries.first { it.key.name.startsWith("AWT-EventQueue") }.value.take(25).joinToString("\n  "))
            Runtime.getRuntime().halt(4)
        }.apply { isDaemon = true }.start()
        try {
            delay(3000)
            ui {
                WindowManager.getInstance().getFrame(project)!!.setSize(1360, 860)
                val windows = ToolWindowManager.getInstance(project)
                windows.toolWindowIds.forEach { windows.getToolWindow(it)?.hide() }
            }
            val parts = mapOf<String, suspend (Project) -> Unit>(
                "colors" to ::colors, "structure" to ::structure, "hover" to ::hover, "goto" to ::goTo,
                "error" to ::error, "panel" to ::panel, "preview" to ::preview, "package" to ::wholePackage, "state" to ::keptState, "pictures" to ::pictures,
                "wizard" to ::wizard, "runs" to ::runs, "options" to ::options,
                "init" to ::init, "workspace" to ::workspace, "tabs" to ::tabs, "packages" to ::packages, "menus" to ::menus,
            )
            for (part in System.getProperty("blood.demo.parts").split(",")) parts.getValue(part)(project)
            val log = com.intellij.openapi.application.PathManager.getLogDir().resolve("idea.log").toFile().readText().substringAfterLast("IDE STARTED")
            val severe = log.lines().filter { " SEVERE - " in it }
            note("severe log lines: ${severe.size}" + severe.take(3).joinToString("") { "\n  " + it.take(260) })
        } catch (e: Throwable) {
            note("FAILED " + e.stackTraceToString().lines().take(8).joinToString("\n"))
            modal { dialog()?.let { d -> note("dialog holds " + all(d).filter { it.isShowing }.map(::described)) } }
            runCatching { shot(project, "failed") }
        } finally {
            modal { Window.getWindows().filterIsInstance<JDialog>().forEach { it.dispose() } }
            // A sandbox that will not end by itself: this is a process of the demo's own.
            Thread { Thread.sleep(15_000); Runtime.getRuntime().halt(3) }.apply { isDaemon = true }.start()
            // Later, so this activity has ended when the IDE waits for its activities.
            ApplicationManagerEx.getApplicationEx().let { it.invokeLater { it.exit(true, true) } }
        }
    }

    private suspend fun colors(project: Project) {
        open(project, "main.blood")
        waitFor("folding from the server") { ui { editor(project)!!.foldingModel.allFoldRegions.isNotEmpty() } }
        ui {
            val e = editor(project)!!
            val keys = HashSet<String>()
            val tokens = e.highlighter.createIterator(0)
            while (!tokens.atEnd()) { tokens.textAttributesKeys.forEach { keys.add(it.externalName) }; tokens.advance() }
            note("file type ${e.virtualFile!!.fileType.name}, ${keys.size} kinds of color: ${keys.sorted()}")
            note("folds: " + e.foldingModel.allFoldRegions.map { e.document.getLineNumber(it.startOffset) + 1 })
            act(e, "CommentByLineComment")
            note("line comment gives: " + e.document.text.lines()[0])
            e.caretModel.moveToOffset(0)
            act(e, "CommentByLineComment")
        }
        shot(project, "colors")
    }

    private suspend fun structure(project: Project) {
        ui { ToolWindowManager.getInstance(project).getToolWindow("Structure")!!.activate(null) }
        delay(5000)
        ui {
            val window = ToolWindowManager.getInstance(project).getToolWindow("Structure")!!
            val tree = all(window.component).filterIsInstance<JTree>().firstOrNull()
            note("structure: " + tree?.let { t -> (0 until t.rowCount).map { t.getPathForRow(it).lastPathComponent.toString() } })
        }
        shot(project, "structure")
        ui { ToolWindowManager.getInstance(project).getToolWindow("Structure")!!.hide() }
    }

    private suspend fun hover(project: Project) {
        rest(project, "greet", last = true)
        if (ui { popups() }.isEmpty()) {
            ui { editor(project)!!.let { it.caretModel.moveToOffset(it.document.text.lastIndexOf("greet()") + 2); act(it, "QuickJavaDoc") } }
            delay(3000)
            ui { note("quick documentation: " + popups().map { it.javaClass.simpleName + " " + it.size }) }
        }
        shot(project, "hover")
        leave(project)
    }

    private suspend fun goTo(project: Project) {
        ui {
            val e = editor(project)!!
            e.caretModel.moveToOffset(e.document.text.lastIndexOf("greet()") + 2)
            act(e, "GotoDeclaration")
        }
        delay(3000)
        ui { val at = editor(project)!!.caretModel.logicalPosition; note("go to definition of greet: line ${at.line + 1}, column ${at.column + 1}") }
    }

    private suspend fun error(project: Project) {
        open(project, "wrong.blood")
        waitFor("the error") { ui { errors(project).isNotEmpty() } }
        ui { note("errors: " + errors(project)) }
        rest(project, "\"text\"", last = true)
        shot(project, "error")
        leave(project)
    }

    private suspend fun panel(project: Project) {
        val commands = project.service<Commands>()
        ui { ToolWindowManager.getInstance(project).getToolWindow("Blood")!!.activate(null) }
        waitFor("the version") { commands.version.isNotEmpty() }
        delay(2000)
        note("version: ${commands.version}")
        shot(project, "panel")
        clicked(project, "Check")
        ended(commands.code)
        note("check: ${commands.code.phase}, ${commands.code.status}, first error ${commands.code.problem}")
        shot(project, "panel-check")
    }

    // The project holds switches.blood, a view with three switches.
    private suspend fun preview(project: Project) {
        val preview = project.service<Preview>()
        open(project, "switches.blood")
        ui { ToolWindowManager.getInstance(project).getToolWindow("Blood Preview")!!.activate(null) }
        waitFor("the view", 240) { preview.error.isNotEmpty() || preview.surface?.frame != null }
        delay(2000)
        note("preview: error '${preview.error}', texts ${texts(preview)}")
        shot(project, "preview")
        val aliases = preview.surface!!.frame!!.shapes.filterIsInstance<Run>().first { it.text == "Show aliases" }
        press(project, preview, aliases.box)
        shot(project, "preview-clicked")
        note("boxes after the click: ${preview.surface!!.frame!!.shapes.size}, failure ${preview.surface!!.failure}")
        // The view binds R to reversing its rows.
        ui {
            val target = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
            for ((id, code) in listOf(KeyEvent.KEY_PRESSED to KeyEvent.VK_R, KeyEvent.KEY_TYPED to KeyEvent.VK_UNDEFINED, KeyEvent.KEY_RELEASED to KeyEvent.VK_R)) {
                target.dispatchEvent(KeyEvent(target, id, System.currentTimeMillis(), 0, code, 'r'))
            }
        }
        delay(1500)
        note("rows after pressing R, top to bottom: " + preview.surface!!.frame!!.shapes.filterIsInstance<Run>().sortedBy { it.box.y }.map { it.text })
        shot(project, "preview-key")
        val before = preview.surface
        save(project, "Clean up speech", "Edited in IntelliJ")
        val saved = System.nanoTime()
        waitFor("the rebuilt view", 240) { preview.error.isNotEmpty() || preview.surface !== before }
        note("redrawn %.1f s after the save: error '${preview.error}', texts ${texts(preview)}".format((System.nanoTime() - saved) / 1e9))
        delay(1500)
        shot(project, "preview-saved")
        val good = preview.surface
        save(project, "s.cleanup = !s.cleanup", "s.cleanup = 1")
        waitFor("the refusal", 240) { preview.error.isNotEmpty() }
        delay(1000)
        note("a broken view: last good one still up ${preview.surface === good}, error '${preview.error}'")
        shot(project, "preview-error")
        val broken = System.nanoTime()
        save(project, "s.cleanup = 1", "s.cleanup = !s.cleanup")
        waitFor("the repaired view", 240) { preview.error.isEmpty() }
        note("repaired %.1f s after the save".format((System.nanoTime() - broken) / 1e9))
    }

    // samples/trail: a photo, icons of every kind, and lines, curves, rings and a triangle.
    private suspend fun pictures(project: Project) {
        val preview = project.service<Preview>()
        open(project, "trail.blood")
        ui { ToolWindowManager.getInstance(project).getToolWindow("Blood Preview")!!.activate(null) }
        waitFor("the view", 120) { preview.error.isNotEmpty() || preview.surface?.frame != null }
        delay(1500)
        fun kinds() = preview.surface?.frame?.shapes.orEmpty().groupingBy { it::class.simpleName }.eachCount()
        note("pictures: error '${preview.error}', note '${preview.note}', drawn ${kinds()}, photo ${preview.surface?.picture(1)?.width} wide")
        shot(project, "pictures")
        press(project, preview, preview.surface!!.frame!!.shapes.filterIsInstance<Run>().first { it.text == "Saved" }.box)
        note("clicked: ${preview.surface!!.frame!!.shapes.filterIsInstance<Icon>().map { it.name }}")
        shot(project, "pictures-clicked")
    }

    // samples/shop again: what a click changed outlives an edit, until the Model has another shape.
    private suspend fun keptState(project: Project) {
        val preview = project.service<Preview>()
        suspend fun edit(what: String, file: String, from: String, to: String) {
            val before = preview.surface
            val old = preview.error
            open(project, file)
            save(project, from, to)
            waitFor(what, 120) { preview.surface !== before || (preview.error.isNotEmpty() && preview.error != old) }
            delay(700)
            note("$what: error '${preview.error.take(300)}', note '${preview.note}', texts ${texts(preview)}")
        }
        open(project, "app/list.blood")
        ui { ToolWindowManager.getInstance(project).getToolWindow("Blood Preview")!!.activate(null) }
        waitFor("the view", 120) { preview.error.isNotEmpty() || preview.surface?.frame != null }
        delay(1000)
        note("state, first: error '${preview.error}', texts ${texts(preview)}")
        press(project, preview, preview.surface!!.frame!!.shapes.filterIsInstance<Run>().first { it.text == "Camping stove" }.box)
        note("clicked: ${texts(preview)}")
        edit("same Model", "app/parts/row.blood", "\"Camping stove\"", "\"Gas stove\"")
        shot(project, "state-kept")
        edit("new field in Packed", "app/parts/row.blood", "    map: bool = false", "    map: bool = false\n    rope: bool = false")
        shot(project, "state-reset")
        press(project, preview, preview.surface!!.frame!!.shapes.filterIsInstance<Run>().first { it.text == "Paper map" }.box)
        val good = preview.surface
        open(project, "app/parts/row.blood")
        save(project, "rope: bool = false", "rope: bool = nonsense")
        waitFor("the refusal", 120) { preview.error.isNotEmpty() }
        note("broken edit: same view ${preview.surface === good}, texts ${texts(preview)}")
        ui { preview.startOver() }
        delay(500)
        note("start over while broken: ${texts(preview)}")
        edit("a Model JSON cannot hold", "app/parts/row.blood", "rope: bool = nonsense", "rope: ui.ImageId = ui.ImageId.none()")
    }

    // samples/shop: a view whose rows come from another file and whose words come from another package.
    private suspend fun wholePackage(project: Project) {
        val preview = project.service<Preview>()
        open(project, "app/list.blood")
        ui { ToolWindowManager.getInstance(project).getToolWindow("Blood Preview")!!.activate(null) }
        waitFor("the view", 240) { preview.error.isNotEmpty() || preview.surface?.frame != null }
        delay(2000)
        note("package: error '${preview.error}', note '${preview.note}', texts ${texts(preview)}")
        press(project, preview, preview.surface!!.frame!!.shapes.filterIsInstance<Run>().first { it.text == "Camping stove" }.box)
        note("after a click: ${texts(preview)}")
        shot(project, "package")
        var before = preview.surface
        open(project, "app/parts/row.blood")
        save(project, "\"Paper map\"", "\"Map of the lake\"")
        waitFor("the rebuilt view", 240) { preview.error.isNotEmpty() || preview.surface !== before }
        delay(1000)
        note("after saving parts/row.blood: view ${preview.view?.name}, error '${preview.error}', texts ${texts(preview)}")
        shot(project, "package-other-file")
        before = preview.surface
        val lone = LocalFileSystem.getInstance().refreshAndFindFileByPath(System.getProperty("blood.demo.lone"))!!
        ui { FileEditorManager.getInstance(project).openFile(lone, true) }
        waitFor("the lone view", 240) { preview.error.isNotEmpty() || preview.surface !== before }
        note("a file whose package does not resolve: error '${preview.error}', note '${preview.note}', texts ${texts(preview)}")
    }

    private suspend fun save(project: Project, old: String, new: String) = ui {
        val document = editor(project)!!.document
        WriteCommandAction.runWriteCommandAction(project) { document.setText(document.text.replace(old, new)) }
        FileDocumentManager.getInstance().saveDocument(document)
    }

    private fun texts(preview: Preview) = preview.surface?.frame?.shapes?.filterIsInstance<Run>()?.map { it.text }

    // The canvas fills the bottom of the window's content, at the size the preview was told.
    private suspend fun press(project: Project, preview: Preview, box: Box) {
        ui {
            val content = ToolWindowManager.getInstance(project).getToolWindow("Blood Preview")!!.contentManager.contents.first().component
            mouse(content, Point((box.x + 10).toInt(), (content.height - preview.size.second + box.y + box.h / 2).toInt()))
        }
        delay(1500)
    }

    private fun mouse(content: Component, at: Point) {
        val target = SwingUtilities.getDeepestComponentAt(content, at.x, at.y)
        val local = SwingUtilities.convertPoint(content, at, target)
        val now = System.currentTimeMillis()
        val left = InputEvent.BUTTON1_DOWN_MASK
        for ((id, mask, count) in listOf(
            Triple(MouseEvent.MOUSE_MOVED, 0, 0), Triple(MouseEvent.MOUSE_PRESSED, left, 1), Triple(MouseEvent.MOUSE_RELEASED, 0, 1),
        )) target.dispatchEvent(MouseEvent(target, id, now, mask, local.x, local.y, count, false, if (count == 0) 0 else MouseEvent.BUTTON1))
    }

    private suspend fun rest(project: Project, text: String, last: Boolean) {
        ui { editor(project)!!.let { it.scrollingModel.scrollTo(it.offsetToLogicalPosition(it.document.text.lastIndexOf(text)), ScrollType.MAKE_VISIBLE) } }
        for (step in 0..3) {
            ui {
                val e = editor(project)!!
                val at = if (last) e.document.text.lastIndexOf(text) else e.document.text.indexOf(text)
                val xy = e.offsetToXY(at + 2)
                move(e.contentComponent, xy.x + step, xy.y + e.lineHeight / 2)
            }
            delay(150)
        }
        delay(3500)
        ui { note("hover on $text: popups " + popups().map { w -> all(w).filterIsInstance<javax.swing.text.JTextComponent>().map { it.document.getText(0, it.document.length).trim() } }) }
    }

    private suspend fun leave(project: Project) {
        ui { move(editor(project)!!.contentComponent, 600, 700) }
        delay(1500)
    }

    private fun move(c: Component, x: Int, y: Int) = Toolkit.getDefaultToolkit().systemEventQueue
        .postEvent(MouseEvent(c, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0, x, y, 0, false, 0))

    private fun errors(project: Project): List<String> =
        DocumentMarkupModel.forDocument(editor(project)!!.document, project, false)?.allHighlighters.orEmpty()
            .mapNotNull { HighlightInfo.fromRangeHighlighter(it) }
            .filter { it.severity >= HighlightSeverity.ERROR }
            .map { "${it.description} at '${it.text}'" }

    private suspend fun open(project: Project, name: String) {
        val file = LocalFileSystem.getInstance().refreshAndFindFileByPath("${project.basePath}/$name")!!
        ui { FileEditorManager.getInstance(project).openFile(file, true) }
        delay(3000)
    }

    private fun editor(project: Project): Editor? = FileEditorManager.getInstance(project).selectedTextEditor

    private fun act(e: Editor, id: String) =
        ActionUtil.invokeAction(ActionManager.getInstance().getAction(id), EditorUtil.getEditorDataContext(e), "demo", null, null)

    private fun popups() = Window.getWindows().filter { it.isShowing && it !is java.awt.Frame }

    private fun all(c: Component): List<Component> =
        listOf(c) + (c as? Container)?.components.orEmpty().flatMap(::all)

    // A real capture of the IDE window; a popup is a window of its own, captured too and laid where it stood.
    private suspend fun shot(project: Project, name: String) {
        val frame = ui { WindowManager.getInstance().getFrame(project)!! }
        val picture = capture(frame) ?: return note("$name.png: screencapture gave nothing")
        val popups = ui { popups() }
        val scale = picture.width.toDouble() / frame.width
        for (w in popups) {
            val g = picture.createGraphics()
            capture(w)?.let { g.drawImage(it, ((w.x - frame.x) * scale).toInt(), ((w.y - frame.y) * scale).toInt(), null) }
            g.dispose()
        }
        ImageIO.write(picture, "png", File(out, "$name.png"))
        note("$name.png: screencapture of the window and ${popups.size} popups")
    }

    private suspend fun capture(window: Window): BufferedImage? {
        val number = ui { Foundation.invoke(MacUtil.getWindowFromJavaWindow(window), "windowNumber").toInt() }
        return withContext(Dispatchers.IO) {
            val file = File.createTempFile("window", ".png", out)
            try {
                ProcessBuilder("/usr/sbin/screencapture", "-x", "-o", "-l$number", file.path).start().waitFor(20, TimeUnit.SECONDS)
                ImageIO.read(file)
            } finally {
                file.delete()
            }
        }
    }

    private suspend fun waitFor(what: String, halves: Int = 60, done: suspend () -> Boolean) {
        repeat(halves) { if (done()) return; delay(500) }
        note("gave up waiting for $what")
    }

    private suspend fun <T> ui(block: () -> T): T = withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { block() }

    private fun note(text: String) = log.appendText(text + "\n")

    // A folder with a lone Blood file becomes a workspace, then gets a package and a file.
    private suspend fun init(project: Project) {
        open(project, "notes.blood")
        ui { ToolWindowManager.getInstance(project).getToolWindow("Blood")!!.activate(null) }
        delay(2000)
        shot(project, "init-banner")
        clicked(project, "Initialize Blood Project…")
        waitFor("the dialog") { modal { dialog()?.title == "Initialize Blood Project" } }
        delay(800)
        modal { all(dialog()!!).filterIsInstance<javax.swing.JRadioButton>().first { it.text == "Workspace" || it.text.startsWith("Workspace") }.doClick() }
        shot(project, "init-dialog")
        modal { all(dialog()!!).filterIsInstance<JButton>().first { it.text == "OK" }.doClick() }
        delay(3000)
        note("made: " + tree(project))
        val folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(java.nio.file.Path.of(project.basePath!!))!!
        for ((id, title, name) in listOf(Triple("Blood.NewPackage", "New Blood Package", "shop"), Triple("Blood.NewFile", "New Blood File", "extra"))) {
            val at = if (name == "extra") folder.findChild("shop")!! else folder
            val context = com.intellij.openapi.actionSystem.impl.SimpleDataContext.builder()
                .add(com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT, project).add(com.intellij.openapi.actionSystem.CommonDataKeys.VIRTUAL_FILE, at).build()
            ApplicationManagerEx.getApplicationEx().invokeLater({
                val action = ActionManager.getInstance().getAction(id)
                action.actionPerformed(com.intellij.openapi.actionSystem.AnActionEvent.createEvent(action, context, null, "", com.intellij.openapi.actionSystem.ActionUiKind.NONE, null))
            }, ModalityState.nonModal())
            waitFor(title) { modal { dialog()?.title == title } }
            delay(600)
            modal { all(dialog()!!).filterIsInstance<javax.swing.JTextField>().first().text = name }
            delay(300)
            modal { all(dialog()!!).filterIsInstance<JButton>().first { it.text == "OK" }.doClick() }
            delay(2500)
            folder.refresh(false, true)
        }
        note("then: " + tree(project))
        note("workspace.blood: " + File(project.basePath, "workspace.blood").readText())
        note("extra.blood: " + File(project.basePath, "shop/extra.blood").readText().trim())
        val run = project.service<Commands>().code
        done(project, run, "Check")
        shot(project, "init-made")
    }

    // Two packages that both have `greet`: run and build one, ask about the right name, stop an add.
    private suspend fun workspace(project: Project) {
        val commands = project.service<Commands>()
        open(project, "util/main.blood")
        ui { ToolWindowManager.getInstance(project).getToolWindow("Blood")!!.activate(null) }
        delay(2000)
        done(project, commands.code, "Build")
        shot(project, "workspace")
        clicked(project, "Run")
        waitFor("the run") { ui { RunContentManager.getInstance(project).selectedContent?.processHandler?.isProcessTerminated == true } }
        note("ran ${ui { RunContentManager.getInstance(project).selectedContent!!.let { it.displayName + ", exit " + it.processHandler!!.exitCode } }}")
        // The second is asked for while the first still runs.
        ui { val e = editor(project)!!; e.caretModel.moveToOffset(e.document.text.indexOf("greet(") + 2); act(e, "Blood.CheckFile"); act(e, "Blood.ShowCallers") }
        delay(500)
        ended(commands.code)
        ended(commands.code)
        note("callers: ${commands.code.status}; ${commands.code.output.lines.take(3)}")
        tab(project, "Packages")
        val run = commands.packages
        val before = File(project.basePath, "workspace.blood").readText()
        clicked(project, "Add…")
        waitFor("the dialog") { modal { dialog()?.title == "Add Package" } }
        delay(800)
        modal {
            val names = all(dialog()!!).filterIsInstance<javax.swing.JComboBox<*>>().first { it.itemCount > 20 }
            names.selectedIndex = (0 until names.itemCount).first { names.getItemAt(it).toString().startsWith("http —") }
            all(dialog()!!).filterIsInstance<JButton>().first { it.text == "Add" }.doClick()
        }
        ended(run)
        clicked(project, "Review…")
        waitFor("the question") { modal { dialog() != null } }
        modal { all(dialog()!!).filterIsInstance<JButton>().first { it.text == "Allow and Add" }.doClick() }
        waitFor("the add to start") { ui { run.phase == Phase.RUNNING } }
        note("grants while it runs: " + File(project.basePath, "workspace.blood").readText().contains("Grant"))
        ui { run.stop() }
        ended(run)
        note("stopped: ${run.phase} ${run.status}; workspace.blood as before: ${File(project.basePath, "workspace.blood").readText() == before}")
    }

    private fun tree(project: Project) = File(project.basePath!!).let { root ->
        root.walk().onEnter { it == root || !it.name.startsWith(".") }.filter { it.isFile }.map { it.relativeTo(root).path }.sorted().toList()
    }

    // Each tab of the Blood window, its buttons pressed with the mouse.
    private suspend fun tabs(project: Project) {
        val commands = project.service<Commands>()
        open(project, "main.blood")
        ui { ToolWindowManager.getInstance(project).getToolWindow("Blood")!!.activate(null) }
        waitFor("the version") { commands.version.isNotEmpty() }
        delay(2000)
        tab(project, "Code")
        for (button in listOf("Check", "Lint", "Build", "Find dead code", "Outline", "Hot spots", "Reload into the store")) done(project, commands.code, button)
        done(project, commands.code, "Fix lint findings…")
        shot(project, "tab-code")
        done(project, commands.code, "Apply these fixes")
        delay(1000)
        note("clones left: " + ui { editor(project)!!.document.text.split(".clone()").size - 1 })
        clicked(project, "Test failures again")
        waitFor("the run") { ui { RunContentManager.getInstance(project).selectedContent?.processHandler?.isProcessTerminated == true } }
        note("failures again: " + ui { RunContentManager.getInstance(project).selectedContent!!.displayName })
        delay(1000)
        ui { ToolWindowManager.getInstance(project).getToolWindow("Run")!!.hide() }
        tab(project, "Toolchain")
        for (button in listOf("Daemon status", "Prune…", "Check for updates")) done(project, commands.toolchain, button)
        shot(project, "tab-toolchain")
        tab(project, "Guide")
        delay(2500)
        shot(project, "tab-guide")
        // The list's second row and on, by keyboard: down to `language`, which is Markdown.
        ui {
            val content = ToolWindowManager.getInstance(project).getToolWindow("Blood")!!.contentManager.selectedContent!!.component
            mouse(content, Point(60, 26))
        }
        delay(700)
        ui {
            val content = ToolWindowManager.getInstance(project).getToolWindow("Blood")!!.contentManager.selectedContent!!.component
            mouse(content, Point(60, 26 + 24 + 24 * 3))
        }
        delay(2000)
        shot(project, "tab-guide-topic")
    }

    // A package that asks for permissions is added, looked at and removed again.
    private suspend fun packages(project: Project) {
        val run = project.service<Commands>().packages
        open(project, "package.blood")
        ui { ToolWindowManager.getInstance(project).getToolWindow("Blood")!!.activate(null) }
        delay(2000)
        tab(project, "Packages")
        for (wanted in listOf("csv", "http")) {
            clicked(project, "Add…")
            waitFor("the dialog") { modal { dialog()?.title == "Add Package" } }
            delay(800)
            modal {
                val names = all(dialog()!!).filterIsInstance<javax.swing.JComboBox<*>>().first { it.itemCount > 20 }
                names.selectedIndex = (0 until names.itemCount).first { names.getItemAt(it).toString().startsWith("$wanted —") }
            }
            if (wanted == "csv") shot(project, "packages-add")
            modal { all(dialog()!!).filterIsInstance<JButton>().first { it.text == "Add" }.doClick() }
            ended(run)
            note("add $wanted: ${run.phase} ${run.status}, next '${run.next?.label}'")
            if (wanted == "csv") { done(project, run, "Add it"); continue }
            shot(project, "packages-asks")
            clicked(project, "Review…")
            waitFor("the question") { modal { dialog() != null } }
            delay(800)
            shot(project, "packages-allow")
            modal { all(dialog()!!).filterIsInstance<JButton>().first { it.text == "Allow and Add" }.doClick() }
            ended(run)
            note("allowed: ${run.phase} ${run.status}")
        }
        delay(1500)
        note("package.blood: " + File(project.basePath, "package.blood").readText())
        for (button in listOf("Why", "Info", "Lock", "Fetch", "Update…")) done(project, run, button)
        shot(project, "packages")
        // The second package's, which is http's.
        clicked(project, "Remove…", last = true)
        waitFor("the question") { modal { dialog() != null } }
        modal { all(dialog()!!).filterIsInstance<JButton>().first { it.text == "Remove" }.doClick() }
        ended(run)
        note("removed: ${run.phase} ${run.status}; package.blood: " + File(project.basePath, "package.blood").readText())
    }

    // The Blood menu of the editor, on the name at the caret.
    private suspend fun menus(project: Project) {
        val run = project.service<Commands>().code
        open(project, "main.blood")
        for (id in listOf("ShowSource", "ShowDocs", "ShowCallers", "ShowExpanded", "CheckFile", "LintFile", "OutlineFile")) {
            ui { val e = editor(project)!!; e.caretModel.moveToOffset(e.document.text.indexOf("greet(") + 2); act(e, "Blood.$id") }
            ended(run)
            note("$id: ${run.status}; ${run.output.lines.take(4)}")
            if (id != "ShowCallers") continue
            shot(project, "menu-callers")
            clicked(project, "main.blood:11", part = true)
            delay(800)
            note("caret line after a click on main.blood:11: " + ui { editor(project)!!.caretModel.logicalPosition.line + 1 })
        }
        for ((group, place) in listOf("Blood.Editor" to "EditorPopup", "Blood.Files" to "ProjectViewPopup", "Blood.Menu" to "MainMenu", "Blood.New" to "NewGroup")) {
            val menu = ActionManager.getInstance().getAction(group) as com.intellij.openapi.actionSystem.DefaultActionGroup
            note("$place: " + ui { menu.getChildren(ActionManager.getInstance()).map { it.templateText } })
        }
    }

    private suspend fun tab(project: Project, name: String) {
        ui { ToolWindowManager.getInstance(project).getToolWindow("Blood")!!.contentManager.let { m -> m.setSelectedContent(m.contents.first { it.displayName == name }) } }
        delay(1200)
    }

    private suspend fun done(project: Project, run: blood.intellij.Runner, button: String) {
        clicked(project, button)
        ended(run)
        note("$button: ${run.phase}, ${run.status}, next '${run.next?.label}', ${run.output.lines.size} lines")
    }

    private suspend fun ended(run: blood.intellij.Runner) {
        delay(300)
        waitFor("the command to end") { ui { run.phase != Phase.RUNNING } }
        delay(700)
    }

    // Finds a Compose control by the text it tells screen readers, and presses it.
    private suspend fun clicked(project: Project, text: String, last: Boolean = false, part: Boolean = false) = ui {
        val content = ToolWindowManager.getInstance(project).getToolWindow("Blood")!!.contentManager.selectedContent!!.component
        val found = ArrayList<java.awt.Rectangle>()
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        fun visit(c: javax.accessibility.Accessible, depth: Int) {
            if (seen.size > 4000 || !seen.add(c)) return
            val context = c.accessibleContext ?: return
            val at = context.accessibleComponent
            val name = context.accessibleName.orEmpty()
            if (at != null && name == text) runCatching { found.add(java.awt.Rectangle(at.locationOnScreen, at.size)) }
            if (at != null && part && text in name) runCatching {
                val letter = context.accessibleText.getCharacterBounds(name.indexOf(text) + 2)
                found.add(letter.apply { translate(at.locationOnScreen.x, at.locationOnScreen.y) })
            }
            if (depth < 60) for (i in 0 until context.accessibleChildrenCount) context.getAccessibleChild(i)?.let { visit(it, depth + 1) }
        }
        for (c in all(content)) (c as? javax.accessibility.Accessible)?.let { visit(it, 0) }
        val box = (if (last) found.maxByOrNull { it.y } else found.minByOrNull { it.width * it.height }) ?: return@ui note("no control '$text'")
        val origin = content.locationOnScreen
        // Posted, because a button may open a dialog that holds the UI thread.
        ApplicationManagerEx.getApplicationEx().invokeLater({ mouse(content, Point(box.x - origin.x + minOf(box.width / 2, 40), box.y - origin.y + box.height / 2)) }, ModalityState.nonModal())
    }

    // Gutter icons, a test run in the tree, a failed one opened from there, and `run` with a clickable place.
    private suspend fun runs(project: Project) {
        open(project, "main.blood")
        waitFor("the gutter icons") { ui { gutter(project).isNotEmpty() } }
        ui { for ((line, icon) in gutter(project)) note("gutter line $line: ${icon.tooltipText}, menu ${(icon.popupMenuActions as com.intellij.openapi.actionSystem.DefaultActionGroup).getChildren(ActionManager.getInstance()).map { it.templateText }}") }
        press(project, 0)
        note("run printed: " + finished(project).trim())
        shot(project, "runs-main")
        ui { blood.intellij.BloodRun.launch(project, "test") }
        finished(project)
        delay(2500)
        ui {
            val view = RunContentManager.getInstance(project).selectedContent!!.executionConsole as com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
            val root = view.resultsViewer.testsRootNode as com.intellij.execution.testframework.sm.runner.SMTestProxy
            note("tree: " + root.allTests.drop(1).map { "${it.name} ${it.magnitudeInfo}" })
            val failed = root.allTests.first { it.isLeaf && it.isDefect }
            val at = failed.getDescriptor(failed.getLocation(project, com.intellij.psi.search.GlobalSearchScope.allScope(project)), view.properties)
            note("source of '${failed.name}': $at ${(at as? com.intellij.openapi.fileEditor.OpenFileDescriptor)?.offset}")
        }
        shot(project, "runs-tests")
    }

    // The configuration page with the options read from `blood --help-all`.
    private suspend fun options(project: Project) {
        open(project, "main.blood")
        for (verb in listOf("test", "build")) {
            ApplicationManagerEx.getApplicationEx().invokeLater { blood.intellij.BloodRun.launch(project, verb, edit = true, given = if (verb == "test") mapOf("--seeds" to "20", "--show-output" to "") else mapOf("--emit" to "cdylib", "--release" to "")) }
            waitFor("the dialog") { modal { dialog() != null } }
            delay(3000)
            modal { note("$verb options: " + all(dialog()!!).filter { it.isShowing }.mapNotNull { c -> when (c) { is javax.swing.JCheckBox -> c.text + if (c.isSelected) "=on" else ""; is javax.swing.JLabel -> c.text.takeIf { it.startsWith("-") }; is javax.swing.JComboBox<*> -> "[${c.selectedItem}]"; else -> null } }) }
            shot(project, "options-$verb")
            modal { all(dialog()!!).filterIsInstance<JButton>().first { it.text == "Cancel" }.doClick() }
            delay(1000)
        }
    }

    private fun gutter(project: Project): List<Pair<Int, com.intellij.openapi.editor.markup.GutterIconRenderer>> = editor(project)!!.let { e ->
        DocumentMarkupModel.forDocument(e.document, project, true).allHighlighters
            .mapNotNull { h -> h.gutterIconRenderer?.let { e.document.getLineNumber(h.startOffset) + 1 to it as com.intellij.openapi.editor.markup.GutterIconRenderer } }.sortedBy { it.first }
    }

    // The first entry of a gutter icon's menu.
    private suspend fun press(project: Project, icon: Int) = ui {
        val menu = gutter(project)[icon].second.popupMenuActions as com.intellij.openapi.actionSystem.DefaultActionGroup
        ActionUtil.invokeAction(menu.getChildren(ActionManager.getInstance())[0], EditorUtil.getEditorDataContext(editor(project)!!), "demo", null, null)
    }

    private suspend fun finished(project: Project): String {
        delay(500)
        waitFor("the run to end") { ui { RunContentManager.getInstance(project).selectedContent?.processHandler?.isProcessTerminated == true } }
        delay(1500)
        return ui { (RunContentManager.getInstance(project).selectedContent?.executionConsole as? com.intellij.execution.impl.ConsoleViewImpl)?.text.orEmpty() }
    }

    // File > New > Project, filled in and confirmed twice: an application, then a workspace.
    private suspend fun wizard(project: Project) {
        GeneralSettings.getInstance().confirmOpenNewProject = GeneralSettings.OPEN_PROJECT_NEW_WINDOW
        for ((kind, folder) in listOf("Application" to "hello-blood", "Workspace" to "shelf")) {
            ApplicationManagerEx.getApplicationEx().invokeLater {
                val frame = WindowManager.getInstance().getFrame(project)!!
                ActionUtil.invokeAction(ActionManager.getInstance().getAction("NewProject"), com.intellij.openapi.actionSystem.impl.SimpleDataContext.getProjectContext(project), "demo", null, null)
                frame.repaint()
            }
            waitFor("the New Project dialog") { modal { dialog() != null } }
            delay(3000)
            modal {
                val list = all(dialog()!!).filterIsInstance<JList<*>>().first { l -> (0 until l.model.size).any { presentation(l, it) == "Blood" } }
                note("generators: " + (0 until list.model.size).map { presentation(list, it) })
                list.selectedIndex = (0 until list.model.size).first { presentation(list, it) == "Blood" }
            }
            delay(1500)
            modal {
                val fields = all(dialog()!!).filterIsInstance<javax.swing.JTextField>().filter { it.isShowing }
                note("fields: " + fields.map { it.text })
                fields[1].text = folder
                fields[2].text = out.path
                if (kind == "Application") all(dialog()!!).filterIsInstance<javax.swing.JCheckBox>().first { it.isShowing }.doClick()
            }
            modal { all(dialog()!!).filterIsInstance<ActionButtonWithText>().first { it.presentation.text == kind }.click() }
            delay(1500)
            shot(project, "wizard-${kind.lowercase()}")
            modal { all(dialog()!!).filterIsInstance<JButton>().first { it.text == "Create" }.doClick() }
            waitFor("the new project") { ui { ProjectManager.getInstance().openProjects.any { it.name == folder } } }
            val made = ui { ProjectManager.getInstance().openProjects.firstOrNull { it.name == folder } } ?: return note("dialog still open: ${modal { dialog() != null }}")
            waitFor("its file") { ui { FileEditorManager.getInstance(made).selectedTextEditor != null } }
            delay(5000)
            note("$folder: " + File(out, folder).walk().filter { it.isFile && ".idea" !in it.path && ".blood/" !in it.path && ".git/" !in it.path }.map { it.relativeTo(File(out, folder)).path }.sorted().toList())
            note("$folder: open ${ui { FileEditorManager.getInstance(made).selectedFiles.map { it.path.removePrefix(out.path) } }}, modules ${com.intellij.openapi.module.ModuleManager.getInstance(made).modules.map { it.name }}")
            ui { WindowManager.getInstance().getFrame(made)!!.setSize(1200, 700) }
            delay(1500)
            shot(made, "wizard-${kind.lowercase()}-made")
        }
        note("workspace.blood: " + File(out, "shelf/workspace.blood").readText())
    }

    private fun described(c: Component) = c.javaClass.simpleName + when (c) {
        is JList<*> -> (0 until c.model.size).map { presentation(c, it) }.toString()
        is javax.swing.text.JTextComponent -> "'${c.text}'"
        is javax.swing.AbstractButton -> "'${c.text}'"
        is javax.swing.JLabel -> "'${c.text}'"
        else -> ""
    }

    private fun dialog() = Window.getWindows().filterIsInstance<JDialog>().firstOrNull { it.isShowing && it.isModal }

    @Suppress("UNCHECKED_CAST")
    private fun presentation(list: JList<*>, i: Int): String = list.model.getElementAt(i).let { e ->
        val shown = (list as JList<Any?>).cellRenderer.getListCellRendererComponent(list, e, i, false, false)
        all(shown).firstNotNullOfOrNull { (it as? javax.swing.JLabel)?.text ?: (it as? com.intellij.ui.SimpleColoredComponent)?.getCharSequence(false)?.toString()?.ifEmpty { null } } ?: e.toString()
    }

    // On the UI thread even while a dialog holds it.
    private suspend fun <T> modal(block: () -> T): T = withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { block() }

    private companion object {
        val started = java.util.concurrent.atomic.AtomicBoolean()
    }
}
