package blood.intellij

import org.jetbrains.plugins.textmate.api.TextMateBundleProvider

/** Colors, comments and brackets: the bundle in `editors/textmate`, copied in by the build. */
class BloodTextMateBundle : TextMateBundleProvider {
    override fun getBundles(): List<TextMateBundleProvider.PluginBundle> =
        listOf(TextMateBundleProvider.PluginBundle("Blood", Toolchain.pluginFolder("textmate")))
}
