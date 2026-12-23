package blood.intellij

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ScaffoldTest {
    private val core = Core(Path.of(System.getProperty("blood.core")))

    @Test fun `names Blood takes`() {
        for (good in listOf("app", "_a", "ui.web", "x_1")) assertNull(Scaffold.nameProblem(good), good)
        for (bad in listOf("", "9x", "a-b", "a b", ".a", "a.", "a..b", "é")) assertNotNull(Scaffold.nameProblem(bad), bad)
        assertEquals("my_app", Scaffold.nameFor("my-app"))
    }

    @Test fun `a member is added through the library`() {
        assertEquals("Workspace { members: [\"app\"] }", core.addMember("Workspace { members: [] }", "app"))
        assertNull(core.addMember("Workspace { members: [\"app\"] }", "app"))
    }

    // Runs the installed blood, as the build itself does.
    @Test fun `blood new makes what each kind opens`() {
        val folder = Files.createTempDirectory("blood-new")
        try {
            for (kind in Kind.entries) {
                assertNull(Scaffold.create(folder.resolve("my-${kind.name.lowercase()}"), kind))
                assertEquals(true, Files.exists(folder.resolve("my-${kind.name.lowercase()}").resolve(kind.opens)))
            }
            val again = Scaffold.create(folder.resolve("my-library"), Kind.LIBRARY)
            assertEquals(true, again!!.startsWith("refusing to overwrite"), again)
            assertNull(Scaffold.create(folder.resolve("other"), Kind.APPLICATION, "given.name"))
            assertEquals(true, "\"given.name\"" in folder.resolve("other/package.blood").readText())
        } finally {
            folder.toFile().deleteRecursively()
        }
    }
}
