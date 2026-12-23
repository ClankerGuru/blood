// The IntelliJ plugin for Blood. Its own Gradle build; nothing else in the repository uses it.
rootProject.name = "blood-intellij"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}
