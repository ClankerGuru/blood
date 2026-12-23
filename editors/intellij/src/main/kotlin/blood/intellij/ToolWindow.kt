package blood.intellij

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import org.jetbrains.jewel.bridge.addComposeTab
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CircularProgressIndicator
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer

class BloodWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val commands = project.service<Commands>()
        commands.refreshVersion()
        val folder = Toolchain.root(project)?.let { FileUtil.getLocationRelativeToUserHome(it.toString()) }
            ?: "No package.blood in the project folder"
        // addComposeTab wraps the content in the IDE's own theme.
        toolWindow.addComposeTab("", isCloseable = false) { BloodPanel(commands, folder) }
    }
}

@Composable
private fun BloodPanel(commands: Commands, folder: String) {
    val quiet = JewelTheme.globalColors.text.info
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Blood", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text(commands.version, color = quiet)
        }
        Text(folder, color = quiet)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val idle = commands.phase != Phase.RUNNING
            DefaultButton(onClick = { commands.start("check") }, enabled = idle) { Text("Check") }
            OutlinedButton(onClick = { commands.start("test") }, enabled = idle) { Text("Test") }
            OutlinedButton(onClick = { commands.start("run") }, enabled = idle) { Text("Run") }
            if (!idle) OutlinedButton(onClick = commands::stop) { Text("Stop") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (commands.phase == Phase.RUNNING) CircularProgressIndicator()
            val color = if (commands.phase == Phase.FAILED) JewelTheme.globalColors.text.error else Color.Unspecified
            Text(commands.status, color = color)
        }
        commands.problem?.let { first ->
            Text(first.message)
            if (first.line > 0) Link("${first.file}:${first.line}", onClick = commands::openProblem)
        }
        val output = commands.output
        if (output.lines.isNotEmpty()) {
            VerticallyScrollableContainer(Modifier.fillMaxWidth().weight(1f)) {
                SelectionContainer {
                    Text(
                        colored(output, JewelTheme.globalColors.text.error, quiet),
                        Modifier.fillMaxWidth().padding(end = 12.dp),
                        style = JewelTheme.editorTextStyle,
                    )
                }
            }
        }
    }
}

private fun colored(output: Output, problem: Color, quiet: Color): AnnotatedString = buildAnnotatedString {
    if (output.dropped > 0) withStyle(SpanStyle(quiet)) { append("(${output.dropped} earlier lines not shown)\n") }
    output.lines.forEachIndexed { i, line ->
        if (i > 0) append('\n')
        if (Core.shipped?.isProblem(line) == true) withStyle(SpanStyle(problem)) { append(line) } else append(line)
    }
}
