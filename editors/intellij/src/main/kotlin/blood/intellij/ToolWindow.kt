package blood.intellij

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import org.jetbrains.jewel.bridge.addComposeTab
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CircularProgressIndicator
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.ListComboBox
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer

class BloodWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val commands = project.service<Commands>()
        commands.refreshVersion()
        // addComposeTab wraps the content in the IDE's own theme.
        toolWindow.addComposeTab("Code", isCloseable = false) { CodeTab(project, commands) }
        toolWindow.addComposeTab("Packages", isCloseable = false) { PackagesTab(project, commands.packages) }
        toolWindow.addComposeTab("Toolchain", isCloseable = false) { ToolchainTab(project, commands) }
        toolWindow.addComposeTab("Guide", isCloseable = false) { GuideTab(project) }
    }
}

@Composable
private fun CodeTab(project: Project, commands: Commands) {
    val run = commands.code
    val quiet = JewelTheme.globalColors.text.info
    Tab {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val folder = commands.root?.let { FileUtil.getLocationRelativeToUserHome(it.toString()) }
            Text(folder ?: "No package.blood in the project folder", Modifier.weight(1f).padding(end = 8.dp), color = quiet, maxLines = 1, overflow = TextOverflow.StartEllipsis)
            Text(commands.version, color = quiet)
        }
        if (commands.root == null) {
            DefaultButton(onClick = { initialize(project) }) { Text("Initialize Blood Project…") }
            return@Tab
        }
        val idle = run.phase != Phase.RUNNING
        // A workspace has no program of its own, so Run and Build are about one of its packages.
        val packages = remember(commands.root) { Packages(project, run) }
        LaunchedEffect(commands.root, run.refreshed) { packages.refresh() }
        val whole = packages.folders.isEmpty() || commands.root in packages.folders
        if (!whole) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Run and build:")
            ListComboBox(packages.folders.map(packages::label), packages.chosen, { packages.chosen = it }, Modifier.width(180.dp))
        }
        Actions {
            DefaultButton(onClick = { run.start("check") }, enabled = idle) { Text("Check") }
            // These two have a window of their own, with a test tree and a program's input.
            OutlinedButton(onClick = { BloodRun.launch(project, "test") }) { Text("Test") }
            OutlinedButton(onClick = { BloodRun.launch(project, "run", if (whole) "" else packages.label(packages.folder!!) + "/") }) { Text("Run") }
            OutlinedButton(onClick = { run.start("build", folder = if (whole) null else packages.folder) }, enabled = idle) { Text("Build") }
            OutlinedButton(onClick = { run.start("lint") }, enabled = idle) { Text("Lint") }
            if (!idle) OutlinedButton(onClick = run::stop) { Text("Stop") }
        }
        Links("Clean up") {
            Link("Fix lint findings…", onClick = { run.start("lint", "--fix", "--dry-run") { _, text ->
                // It exits with 1 when warnings remain that it cannot fix.
                if ("dry run: nothing written" in text) {
                    run.say(Phase.PASSED, "Fixes found")
                    run.next = Next("Apply these fixes") { run.start("lint", "--fix") { _, applied -> if ("committed: wrote" in applied) run.say(Phase.PASSED, run.status) } }
                }
            } }, enabled = idle)
            Link("Find dead code", onClick = { run.start("lint", "--dead") { exit, text ->
                // Finding some is an answer, not a failure.
                if (exit == 1 && "with no live caller" in text) run.say(Phase.PASSED, run.status)
            } }, enabled = idle)
            Link("Test failures again", onClick = { BloodRun.launch(project, "test", given = mapOf("--failed" to "")) })
        }
        Links("Look around") {
            for ((label, flag) in listOf("Modules" to null, "Outline" to "--outline", "Dependencies" to "--deps", "Hot spots" to "--hotspots", "Smells" to "--smells")) {
                Link(label, onClick = { run.start(*listOfNotNull("map", flag).toTypedArray()) }, enabled = idle)
            }
        }
        Links("Measure") {
            Link("Benchmarks", onClick = { BloodRun.launch(project, "bench") })
            Link("Profile…", onClick = { BloodRun.launch(project, "profile", edit = true) })
        }
        Links("More") {
            Link("Command with options…", onClick = { BloodRun.launch(project, "check", edit = true) })
            Link("Reload into the store", onClick = { run.start("load", ".") }, enabled = idle)
        }
        Result(project, run)
    }
}

@Composable
internal fun Tab(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Actions(content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) { content() }

@Composable
internal fun Links(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        GroupHeader(title)
        Actions(content)
    }
}

/** How the last command of [run] went, what it leads to, and what it printed. */
@Composable
internal fun ColumnScope.Result(project: Project, run: Runner) {
    if (run.phase == Phase.IDLE) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (run.phase == Phase.RUNNING) CircularProgressIndicator()
        Text(run.status, Modifier.weight(1f, fill = false), color = if (run.phase == Phase.FAILED) JewelTheme.globalColors.text.error else Color.Unspecified, fontWeight = FontWeight.SemiBold)
        run.next?.let { next -> OutlinedButton(onClick = next.run) { Text(next.label) } }
    }
    run.problem?.let { first ->
        Text(first.message)
        if (first.line > 0) Link("${first.file}:${first.line}", onClick = run::openProblem)
    }
    if (run.output.lines.isEmpty()) return
    val colors = JewelTheme.globalColors.text
    VerticallyScrollableContainer(Modifier.fillMaxWidth().weight(1f)) {
        SelectionContainer {
            Text(colored(project, run, colors.error, colors.info), Modifier.fillMaxWidth().padding(end = 12.dp), style = JewelTheme.editorTextStyle)
        }
    }
}

private fun colored(project: Project, run: Runner, problem: Color, quiet: Color): AnnotatedString = buildAnnotatedString {
    val output = run.output
    if (output.dropped > 0) withStyle(SpanStyle(quiet)) { append("(${output.dropped} earlier lines not shown)\n") }
    output.lines.forEachIndexed { i, line ->
        if (i > 0) append('\n')
        if (Core.shipped?.isProblem(line) == true) withStyle(SpanStyle(problem)) { linked(project, run, line) } else linked(project, run, line)
    }
}

// [line] with its places underlined and leading there.
private fun AnnotatedString.Builder.linked(project: Project, run: Runner, line: String) {
    var at = 0
    for (link in Links.find(line)) {
        append(line.substring(at, link.range.first))
        withLink(LinkAnnotation.Clickable("place", TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))) {
            run.file(link.path)?.let { OpenFileDescriptor(project, it, link.line - 1, link.column - 1).navigate(true) }
        }) { append(line.substring(link.range)) }
        at = link.range.last + 1
    }
    append(line.substring(at))
}
