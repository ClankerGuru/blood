import java.time.Duration
import org.jetbrains.intellij.platform.gradle.tasks.PrepareSandboxTask

// The IntelliJ plugin for Blood.
//
//   ./gradlew buildPlugin                     build/distributions/blood-intellij-<version>.zip
//   ./gradlew runIde -PopenProject=DIR        a separate, throwaway IntelliJ with the plugin loaded
//
// Optional property (-Pname=value):
//   ideaPath   IntelliJ to compile against and run (its Contents folder on a Mac)

plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.compose") version "2.4.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "blood"
version = "0.1.0"

val repo = rootDir.resolve("../..").canonicalFile
val home = File(System.getProperty("user.home"))

val ideaPath = providers.gradleProperty("ideaPath").orNull
    ?: home.resolve("Applications/IntelliJ IDEA.app/Contents").takeIf { it.isDirectory }?.path

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    intellijPlatform {
        if (ideaPath != null) local(ideaPath) else intellijIdea("2026.3.2")
        bundledPlugin("org.jetbrains.plugins.textmate")
        // Compose, Jewel and Skiko as the IDE ships them; the plugin packs no copy of its own.
        bundledPlugin("com.intellij.modules.compose")
        bundledPlugin("com.intellij.platform.testRunner")
    }
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}

kotlin {
    jvmToolchain(25)
}

intellijPlatform {
    buildSearchableOptions = false
    instrumentCode = false
    pluginConfiguration {
        ideaVersion {
            // LspIntegrationProvider is the name this plugin uses; older IDEs only have the previous one.
            sinceBuild = "263"
            untilBuild = provider { null }
        }
    }
}

// The tool window's logic, written in Blood. Builds for the machine it runs on.
val core = layout.buildDirectory.file("core/libblood_intellij.dylib")
val buildCore = tasks.register<Exec>("buildCore") {
    inputs.files(fileTree("core") { include("*.blood") })
    outputs.file(core)
    workingDir("core")
    val installed = home.resolve(".blood/bin/blood")
    commandLine(
        if (installed.canExecute()) installed.path else "blood", "--db", layout.buildDirectory.dir("core-store").get().asFile.path,
        "build", "intellij_core", "--emit", "cdylib", "-o", core.get().asFile.path,
    )
}

tasks.test {
    dependsOn(buildCore)
    systemProperty("blood.core", core.get().asFile.path)
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

// The TextMate bundle is editors/textmate itself, copied next to the plugin's jar.
tasks.withType<PrepareSandboxTask>().configureEach {
    from(repo.resolve("editors/textmate")) { into(pluginName.map { "$it/textmate" }) }
    from(buildCore) { into(pluginName.map { "$it/native" }) }
    // The Blood half of the preview; view.blood is the example standing in for the user's file.
    from("preview") {
        include("*.blood", "package.lock")
        exclude("view.blood", ".blood")
        into(pluginName.map { "$it/preview" })
    }
}

// ./gradlew runIde -PopenProject=DIR -PdemoOut=DIR drives that IDE through the features, writes
// screenshots into demoOut and quits. src/demo is compiled only with -PdemoOut.
val demoOut = providers.gradleProperty("demoOut").orNull
if (demoOut != null) {
    sourceSets.main {
        kotlin.srcDir("src/demo/kotlin")
    }
    tasks.patchPluginXml {
        inputs.property("demo", true)
        doLast {
            val xml = outputFile.get().asFile
            xml.writeText(xml.readText().replace("<!--demo-->", """<postStartupActivity implementation="blood.intellij.demo.Demo"/>"""))
        }
    }
}
tasks.buildPlugin {
    doFirst { check(demoOut == null) { "A demo build is not for installing: drop -PdemoOut." } }
}
tasks.runIde {
    providers.gradleProperty("openProject").orNull?.let { args(it) }
    jvmArgs("-Xmx1536m", "-Didea.trust.all.projects=true", "-Dide.show.tips.on.startup.default.value=false")
    if (demoOut != null) {
        val parts = providers.gradleProperty("demoParts").getOrElse("colors,structure,hover,goto,error,panel")
        jvmArgs("-Dblood.demo.out=$demoOut", "-Dblood.demo.parts=$parts", "-Dblood.demo.lone=${repo.resolve("tools/ui-preview/switches.blood")}")
        timeout.set(Duration.ofMinutes(3))
    }
}
