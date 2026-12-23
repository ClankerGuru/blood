package blood.intellij

import com.intellij.execution.ExecutionException
import com.intellij.execution.util.ExecUtil
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBRadioButton
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.COLUMNS_SHORT
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.selected
import com.intellij.util.execution.ParametersListUtil
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.relativeTo

/** Every option of `blood pkg add`. */
class AddPackageDialog private constructor(private val project: Project, private val folder: Path, known: List<Known>) : DialogWrapper(project) {
    /** One of Blood's own packages, as `blood guide packages` lists it. */
    data class Known(val name: String, val about: String) { override fun toString() = if (about.isEmpty()) name else "$name — $about" }

    private val names = known.toTypedArray()
    private var picked: Known? = names.firstOrNull()
    private var near = ""
    private var address = ""
    private var pin = "tag"
    private var at = ""
    private var inside = ""
    private var hash = ""
    private var alias = ""
    private var forTests = false
    private var allowC = false
    private var callbacks = ""
    private var offline = false
    private var trial = true
    private val caps = CAPS.map { JBCheckBox(it) }
    private lateinit var own: Cell<JBRadioButton>
    private lateinit var local: Cell<JBRadioButton>
    private lateinit var git: Cell<JBRadioButton>

    init { title = "Add Package"; setOKButtonText("Add"); init() }

    override fun createCenterPanel(): DialogPanel = panel {
        buttonsGroup {
            row {
                own = radioButton("Blood’s own:").apply { component.isSelected = true }
                comboBox(names.toList()).bindItem(::picked).align(AlignX.FILL).enabledIf(own.selected).applyToComponent { isSwingPopup = false }
            }
            row {
                local = radioButton("In this workspace:")
                textFieldWithBrowseButton(FileChooserDescriptorFactory.createSingleFolderDescriptor().withTitle("Package Folder"), project) { chosen ->
                    runCatching { chosen.toNioPath().relativeTo(folder).invariantSeparatorsPathString }.getOrElse { chosen.path }
                }.bindText(::near).align(AlignX.FILL).enabledIf(local.selected)
                    .validationOnApply { if (local.component.isSelected && it.text.isBlank()) error("Choose a folder") else null }
            }
            row {
                git = radioButton("From Git:")
                textField().bindText(::address).align(AlignX.FILL).enabledIf(git.selected).applyToComponent { emptyText.text = "github:owner/repo@v1.0.0, or a URL" }
                    .validationOnApply { if (git.component.isSelected && it.text.isBlank()) error("Give a repository") else null }
            }
        }
        indent {
            row("At:") {
                comboBox(listOf("tag", "branch", "rev")).bindItem({ pin }, { pin = it ?: "tag" })
                textField().bindText(::at).columns(COLUMNS_SHORT).applyToComponent { emptyText.text = "when not in the address" }
            }
            row("Folder in it:") { textField().bindText(::inside).align(AlignX.FILL) }
            row("Package name:") { textField().bindText(::alias).columns(COLUMNS_SHORT).comment("When it is not the repository’s name") }
            row("Expected hash:") { textField().bindText(::hash).align(AlignX.FILL) }
        }.enabledIf(git.selected)
        separator()
        row { checkBox("Only for tests").bindSelected(::forTests) }
        collapsibleGroup("Permissions") {
            row { comment("Without any of these Blood says what the package asks for, and you can allow it then.") }
            for (line in caps.chunked(5)) row { line.forEach { cell(it) } }
            lateinit var c: Cell<JBCheckBox>
            row { c = checkBox("Allow C code").bindSelected(::allowC) }
            row("Allow callbacks:") { textField().bindText(::callbacks).align(AlignX.FILL).applyToComponent { emptyText.text = "C function names, spaces between" } }.enabledIf(c.selected)
        }
        row { checkBox("Use only what is downloaded already").bindSelected(::offline) }
        row { checkBox("Show what changes first").bindSelected(::trial) }
    }

    /** What to pass to `blood pkg add`. */
    private fun arguments(): List<String> = buildList {
        add(when { own.component.isSelected -> picked?.name.orEmpty(); local.component.isSelected -> near.trim().let { if (it.startsWith(".")) it else "./$it" }; else -> address.trim() })
        if (git.component.isSelected) {
            for ((flag, value) in listOf("--$pin" to at, "--name" to alias, "--path" to inside, "--hash" to hash)) if (value.isNotBlank()) { add(flag); add(value.trim()) }
        }
        if (forTests) add("--test")
        caps.filter { it.isSelected }.takeIf { it.isNotEmpty() }?.let { add("--caps"); add(it.joinToString(",") { box -> box.text }) }
        if (allowC) add("--allow-ffi")
        if (allowC) for (one in ParametersListUtil.parse(callbacks)) { add("--allow-callback"); add(one) }
        if (offline) add("--offline")
        if (trial) add("--dry-run")
    }

    companion object {
        private val CAPS = listOf("Fs", "Net", "Process", "Env", "Stdio", "Tty", "Clock", "Random", "Db", "Scheduler")
        private val LISTED = Regex("^- ((?:`[a-z0-9_.]+`(?:, )?)+): (.+)$", RegexOption.MULTILINE)

        /** Asks what to add to the package in [folder]; null when cancelled. */
        fun ask(project: Project, folder: Path): List<String>? {
            val known = ProgressManager.getInstance().runProcessWithProgressSynchronously(
                ThrowableComputable<List<Known>, RuntimeException> { known(Guide.read("packages")) }, "Reading Blood's Packages", true, project,
            )
            val dialog = AddPackageDialog(project, folder, known)
            return if (dialog.showAndGet()) dialog.arguments() else null
        }

        fun known(guide: String): List<Known> = LISTED.findAll(guide).flatMap { m ->
            Regex("`([^`]+)`").findAll(m.groupValues[1]).map { Known(it.groupValues[1], m.groupValues[2].replace("`", "")) }
        }.distinctBy { it.name }.sortedBy { it.name }.toList()
    }
}

/** `blood guide`, the manual that comes with the toolchain. */
object Guide {
    /** The text of [topic], in Markdown. Runs `blood`, so not on the UI thread. */
    fun read(topic: String): String {
        val blood = Toolchain.find() ?: return Toolchain.MISSING
        return try {
            ExecUtil.execAndGetOutput(Toolchain.command(blood, blood.parent, "guide", topic), 10_000).let { it.stdout.ifEmpty { it.stderr } }
        } catch (e: ExecutionException) {
            e.message.orEmpty()
        }
    }

    private val TOPIC = Regex("^  (\\S+)\\s{2,}(\\S.*)$", RegexOption.MULTILINE)

    /** The topics with what each is about. */
    fun topics(list: String): List<Pair<String, String>> = TOPIC.findAll(list).map { it.groupValues[1] to it.groupValues[2] }.toList()
}
