package blood.intellij

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.execution.ExecutionException
import com.intellij.execution.util.ExecUtil
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.markdown.bridge.ProvideMarkdownStyling
import org.jetbrains.jewel.intui.markdown.bridge.create
import org.jetbrains.jewel.intui.markdown.bridge.styling.create
import org.jetbrains.jewel.intui.markdown.bridge.styling.extensions.github.tables.create
import org.jetbrains.jewel.markdown.Markdown
import org.jetbrains.jewel.markdown.extensions.github.tables.GfmTableStyling
import org.jetbrains.jewel.markdown.extensions.github.tables.GitHubTableProcessorExtension
import org.jetbrains.jewel.markdown.extensions.github.tables.GitHubTableRendererExtension
import org.jetbrains.jewel.markdown.processing.MarkdownProcessor
import org.jetbrains.jewel.markdown.rendering.MarkdownBlockRenderer
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.ListComboBox
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer

/** An installed toolchain, from a line of `blood toolchain list`: `* 0.0.19 (default)`. */
data class Installed(val version: String, val current: Boolean, val default: Boolean) {
    companion object {
        private val LINE = Regex("^(\\*)?\\s*(\\d\\S*)(.*)$", RegexOption.MULTILINE)
        fun read(list: String): List<Installed> =
            LINE.findAll(list).map { Installed(it.groupValues[2], it.groupValues[1].isNotEmpty(), "default" in it.groupValues[3]) }.toList()
    }
}

@Composable
internal fun ToolchainTab(project: Project, commands: Commands) {
    val run = commands.toolchain
    val quiet = JewelTheme.globalColors.text.info
    val idle = run.phase != Phase.RUNNING
    var installed by remember { mutableStateOf<List<Installed>>(emptyList()) }
    val home = Toolchain.root(project) ?: Toolchain.find()?.parent
    LaunchedEffect(run.phase) {
        if (idle) withContext(Dispatchers.IO) { installed = list(); commands.refreshVersion() }
    }
    Tab {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(commands.version)
            if (Toolchain.find() == null) Link("Get Blood", onClick = { BrowserUtil.browse("https://github.com/anomalyco/blood") })
        }
        Actions {
            OutlinedButton(onClick = {
                // It exits with 1 when there is a newer one.
                run.start("update", "--check", folder = home) { exit, text ->
                    if (exit == 1) {
                        run.say(Phase.PASSED, "Update available: ${text.lineSequence().first()}")
                        run.next = Next("Update…") {
                            if (MessageDialogBuilder.okCancel("Update Blood?", "This replaces the Blood that every project on this computer uses by default.").yesText("Update").ask(project)) run.start("update", folder = home)
                        }
                    }
                }
            }, enabled = idle) { Text("Check for updates") }
            if (!idle) OutlinedButton(onClick = run::stop) { Text("Stop") }
        }
        Links("Installed versions") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (one in installed) Actions {
                    Text(one.version)
                    if (one.default) Text("default", color = quiet)
                    if (!one.default) Link("Make default", onClick = { run.start("toolchain", "default", one.version, folder = home) }, enabled = idle)
                    if (Toolchain.root(project) != null) Link("Pin to this project", onClick = { run.start("toolchain", "use", one.version) }, enabled = idle)
                }
                val wanted = rememberTextFieldState()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextField(wanted, Modifier.width(110.dp), placeholder = { Text("0.0.0") })
                    OutlinedButton(onClick = { run.start("toolchain", "install", wanted.text.toString().trim(), folder = home) }, enabled = idle && wanted.text.isNotBlank()) { Text("Install") }
                }
            }
        }
        Links("Build cache") {
            val limit = rememberTextFieldState()
            TextField(limit, Modifier.width(110.dp), placeholder = { Text("Keep GB") })
            OutlinedButton(onClick = {
                val args = listOf("cache", "prune") + limit.text.toString().trim().let { if (it.isEmpty()) emptyList() else listOf("--max-gb", it) }
                run.start(*args.toTypedArray(), "--dry-run", folder = home) { exit, text ->
                    if (exit == 0 && "would remove 0 entries" !in text) run.next = Next("Remove them") { run.start(*args.toTypedArray(), folder = home) }
                }
            }, enabled = idle) { Text("Prune…") }
        }
        Links("Background helpers") {
            for (what in listOf("status", "start", "stop")) Link("Daemon $what", onClick = { run.start("daemon", what, folder = home) { _, text ->
                // `status` answers with an error when none runs.
                if (what == "status" && "not running" in text) run.say(Phase.PASSED, "The daemon is not running")
            } }, enabled = idle)
            // Not there in an IDE without language servers.
            ActionManager.getInstance().getAction("Blood.RestartServer")?.let { restart ->
                Link("Restart language server", onClick = {
                    val context = com.intellij.openapi.actionSystem.impl.SimpleDataContext.getProjectContext(project)
                    restart.actionPerformed(com.intellij.openapi.actionSystem.AnActionEvent.createEvent(restart, context, null, ActionPlaces.UNKNOWN, com.intellij.openapi.actionSystem.ActionUiKind.NONE, null))
                })
            }
        }
        Result(project, run)
    }
}

private fun list(): List<Installed> {
    val blood = Toolchain.find() ?: return emptyList()
    return try {
        Installed.read(ExecUtil.execAndGetOutput(Toolchain.command(blood, blood.parent, "toolchain", "list"), 10_000).stdout)
    } catch (_: ExecutionException) {
        emptyList()
    }
}

private val HEADING = Regex("^#+ ", RegexOption.MULTILINE)

/** `blood guide`, drawn with the IDE's own Markdown renderer. */
@OptIn(ExperimentalJewelApi::class)
@Composable
internal fun GuideTab(project: Project) {
    var topics by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var chosen by remember { mutableStateOf(0) }
    var text by remember { mutableStateOf("") }
    val processor = remember { MarkdownProcessor(listOf(GitHubTableProcessorExtension)) }
    val styling = remember(JewelTheme.instanceUuid) { MarkdownStyling.create() }
    val renderer = remember(styling) { MarkdownBlockRenderer.create(styling, listOf(GitHubTableRendererExtension(GfmTableStyling.create(), styling))) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { topics = Guide.topics(Guide.read("list")) } }
    LaunchedEffect(topics, chosen) { topics.getOrNull(chosen)?.let { (name, _) -> text = withContext(Dispatchers.IO) { Guide.read(name) } } }
    Tab {
        if (topics.isEmpty()) return@Tab
        ListComboBox(topics.map { it.first }, chosen, { chosen = it }, Modifier.width(200.dp))
        Text(topics[chosen].second, color = JewelTheme.globalColors.text.info)
        VerticallyScrollableContainer(Modifier.fillMaxSize()) {
            // The overview and the std listing are plain text, whose lines Markdown would run together.
            if (!HEADING.containsMatchIn(text)) SelectionContainer { Text(text, Modifier.padding(end = 12.dp), style = JewelTheme.editorTextStyle) }
            else ProvideMarkdownStyling(project, styling, markdownProcessor = processor, markdownBlockRenderer = renderer) { Markdown(text, Modifier.padding(end = 12.dp), selectable = true, onUrlClick = { if (it.startsWith("http")) BrowserUtil.browse(it) }) }
        }
    }
}
