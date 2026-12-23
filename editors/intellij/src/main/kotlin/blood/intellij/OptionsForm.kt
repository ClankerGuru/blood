package blood.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.ui.components.fields.ExpandableTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.panel
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel

/** One control of the form: what it reads from and writes to a configuration's options. */
private class Control(val read: (MutableMap<String, String>) -> Unit, val write: (Map<String, String>) -> Unit)

/**
 * Controls for the options of one verb, laid out from what `blood --help-all` says about them:
 * switches are check boxes, listed values and options that exclude each other are drop-downs, and
 * everything else is a text field that shows Blood's own word for the value.
 */
class OptionsForm(arguments: List<Argument>, changed: () -> Unit) {
    private val controls = ArrayList<Control>()
    val component: DialogPanel
    private val notify = changed

    init {
        val options = arguments.filter { it.flag.isNotEmpty() && it.flag !in Usage.OURS }
        val (common, own) = options.partition { it.verb.isEmpty() }
        component = panel {
            layout(own)
            if (common.isNotEmpty()) collapsibleGroup("Options of Every Command") { layout(common) }
        }
    }

    fun read(): Map<String, String> = LinkedHashMap<String, String>().also { all -> controls.forEach { it.read(all) } }

    fun write(given: Map<String, String>) = controls.forEach { it.write(given) }

    private fun Panel.layout(options: List<Argument>) {
        val top = options.filter { it.needs.isEmpty() }
        val drawn = HashSet<Int>()
        for (one in top) {
            if (one.group == 0) single(one, options)
            else if (drawn.add(one.group)) {
                val ways = top.filter { it.group == one.group }
                // `-x | --fail-fast` are two spellings of one switch.
                val spellings = ways.size == 2 && ways.all { it.shape == "switch" } && !ways[0].flag.startsWith("--") && ways[1].flag.startsWith("--")
                if (spellings) single(ways[1].copy(group = 0), options) else choice(ways, options)
            }
        }
    }

    private fun Panel.single(option: Argument, all: List<Argument>) {
        val box = JBCheckBox(option.flag).apply { addActionListener { notify() } }
        when (option.shape) {
            "switch" -> {
                row("") { cell(box) }
                controls += Control({ if (box.isSelected && box.isEnabled) it[option.key] = "" }, { box.isSelected = option.key in it })
            }
            "optional" -> {
                val value = ComboBox(arrayOf("", *option.value.split('|').toTypedArray())).apply { addActionListener { notify() } }
                row("") { cell(box); cell(value) }
                controls += Control(
                    { if (box.isSelected) it[option.key] = (value.item ?: "").let { v -> if (v.isEmpty()) "" else "=$v" } },
                    { given -> box.isSelected = option.key in given; value.item = given[option.key].orEmpty().removePrefix("=") },
                )
            }
            else -> row("${option.flag}:") {
                val (field, get, set) = value(option)
                cell(field).align(AlignX.FILL)
                controls += Control({ get().trim().takeIf(String::isNotEmpty)?.let { v -> it[option.key] = v } }, { set(it[option.key].orEmpty()) })
            }
        }
        nested(option, all)
    }

    // At most one of [ways]; a text field beside it takes the value of those that have one.
    private fun Panel.choice(ways: List<Argument>, all: List<Argument>) {
        val picker = ComboBox(arrayOf("Default", *ways.map { it.flag }.toTypedArray()))
        val value = JBTextField(16).apply { document.addDocumentListener(onChange()) }
        fun picked() = ways.getOrNull(picker.selectedIndex - 1)
        fun show() {
            value.isVisible = ways.any { it.shape == "value" }
            value.isEnabled = picked()?.shape == "value"
            value.emptyText.text = picked()?.value.orEmpty()
        }
        picker.addActionListener { show(); notify() }
        show()
        row(ways.joinToString(" / ") { it.flag }.let { if (it.length > 34) "${ways[0].flag} …" else it } + ":") { cell(picker); cell(value).align(AlignX.FILL) }
        controls += Control(
            { given -> picked()?.let { way -> if (way.shape != "value") given[way.key] = "" else value.text.trim().takeIf(String::isNotEmpty)?.let { given[way.key] = it } } },
            { given ->
                picker.selectedIndex = ways.indexOfFirst { it.key in given } + 1
                value.text = picked()?.let { given[it.key] }.orEmpty()
                show()
            },
        )
        for (way in ways) nested(way, all)
    }

    private fun Panel.nested(parent: Argument, all: List<Argument>) {
        val children = all.filter { it.needs == parent.flag }
        if (children.isEmpty()) return
        indent { for (child in children) single(child.copy(flag = child.flag), emptyList()) }
    }

    private data class Value(val field: JComponent, val get: () -> String, val set: (String) -> Unit)

    private fun value(option: Argument): Value {
        val listed = option.value.split('|')
        // Capitals and brackets stand for something to fill in; without them the list is complete.
        if (listed.size > 1 && listed.none { word -> word.any { it.isUpperCase() || it == '[' || it == '=' } }) {
            val box = ComboBox(arrayOf("", *listed.toTypedArray())).apply { addActionListener { notify() } }
            return Value(box, { box.item.orEmpty() }, { box.item = it })
        }
        val field = if (option.many) ExpandableTextField() else JBTextField()
        field.emptyText.text = option.value + if (option.many) ", several with spaces between" else ""
        field.document.addDocumentListener(onChange())
        return Value(field, field::getText, field::setText)
    }

    private fun onChange() = object : com.intellij.ui.DocumentAdapter() {
        override fun textChanged(e: javax.swing.event.DocumentEvent) = notify()
    }
}

/** The page of a Blood run configuration. */
class BloodRunEditor : SettingsEditor<BloodRun>() {
    private val verb = ComboBox(Usage.RUNNABLE.toTypedArray())
    private val operands = ExpandableTextField()
    private val more = ExpandableTextField().apply { emptyText.text = "Anything else, as in a terminal" }
    private val program = ExpandableTextField()
    private val place = JPanel(BorderLayout())
    private var form: OptionsForm? = null
    private var arguments: List<Argument> = emptyList()
    // What is chosen, kept here while the form for it is not there yet.
    private var given: Map<String, String> = emptyMap()

    override fun createEditor(): JComponent {
        verb.addActionListener { show(verb.item) }
        ApplicationManager.getApplication().executeOnPooledThread {
            val read = Usage.arguments()
            ApplicationManager.getApplication().invokeLater({ arguments = read; show(verb.item) }, ModalityState.any())
        }
        return panel {
            row("Command:") { cell(verb) }
            row("Of what:") { cell(operands).align(AlignX.FILL) }
            row("Program arguments:") { cell(program).align(AlignX.FILL) }.visibleIf(object : com.intellij.ui.layout.ComponentPredicate() {
                override fun invoke() = verb.item in listOf("run", "profile")
                override fun addListener(listener: (Boolean) -> Unit) { verb.addActionListener { listener(invoke()) } }
            })
            group("Options") { row { cell(place).align(AlignX.FILL) } }
            row("Other options:") { cell(more).align(AlignX.FILL) }
        }
    }

    // The options of [name] in place of those shown.
    private fun show(name: String) {
        val own = arguments.filter { it.verb == name || it.verb.isEmpty() }
        operands.emptyText.text = own.filter { it.shape == "operand" && it.verb == name }.joinToString(" ") { it.value + if (it.many) "…" else "" }
        place.removeAll()
        form = if (own.isEmpty()) null else OptionsForm(own) { given = form?.read() ?: given; fireEditorStateChanged() }.also { it.write(given); place.add(it.component) }
        place.revalidate()
        place.repaint()
        fireEditorStateChanged()
    }

    override fun resetEditorFrom(run: BloodRun) {
        given = LinkedHashMap(run.options.given)
        operands.text = run.options.operands.orEmpty()
        more.text = run.options.more.orEmpty()
        program.text = run.options.program.orEmpty()
        verb.item = run.options.verb
        form?.write(given)
    }

    override fun applyEditorTo(run: BloodRun) {
        val generated = run.isGeneratedName
        run.options.verb = verb.item
        run.options.operands = operands.text.trim()
        run.options.more = more.text.trim()
        run.options.program = program.text.trim()
        run.options.given = LinkedHashMap(form?.read() ?: given)
        if (generated) run.setGeneratedName()
    }
}
