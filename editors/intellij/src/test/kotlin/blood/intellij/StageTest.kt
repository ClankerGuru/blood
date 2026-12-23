package blood.intellij

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StageTest {
    private val temp = Files.createTempDirectory("stage")
    private val project = temp.resolve("project")
    private val copy = temp.resolve("copy")
    private val stage = Stage(copy, Path.of("preview").toAbsolutePath(), Core(Path.of(System.getProperty("blood.core"))))

    @AfterTest fun clean() { temp.toFile().deleteRecursively() }

    private fun file(name: String, text: String): Path =
        project.resolve(name).also { it.parent.createDirectories(); it.writeText(text) }

    private fun shop(): Path {
        file("labels/package.blood", "Package { name: \"labels\" }")
        file("labels/labels.blood", "namespace labels")
        file("app/package.blood", "Package { name: \"shop\", deps: [Dep { name: \"labels\", source: .Path { path: \"../labels\" } }] }")
        file("app/parts/row.blood", "namespace shop.ui")
        file("app/.blood/store", "x")
        file("app/inner/package.blood", "Package { name: \"inner\" }")
        file("package.lock", "Lock {}")
        return file("app/list.blood", "/// A list.\nnamespace shop.ui\n")
    }

    @Test fun `the whole package and its path dependencies are copied, the project is not written`() {
        val view = shop()
        val before = project.toFile().walk().filter { it.isFile }.associate { it to it.readText() }
        val plan = stage.prepare(view)
        assertEquals("shop", plan.entry)
        assertEquals("Workspace { members: [\"app\", \"labels\"] }\n", copy.resolve("workspace.blood").readText())
        assertTrue(copy.resolve("app/parts/row.blood").exists() && copy.resolve("labels/labels.blood").exists())
        assertFalse(copy.resolve("app/.blood").exists() || copy.resolve("app/inner").exists())
        assertTrue("\nnamespace shop.ui\n" in copy.resolve("app/native_frame.blood").readText())
        assertTrue("ui.web" in copy.resolve("app/package.blood").readText())
        assertEquals("Package { name: \"labels\" }", copy.resolve("labels/package.blood").readText())
        assertEquals("Lock {}", copy.resolve("package.lock").readText())
        assertEquals(before, project.toFile().walk().filter { it.isFile }.associate { it to it.readText() })
    }

    @Test fun `only a new manifest asks for a new lock, and deleted files leave the copy`() {
        val view = shop()
        assertTrue(stage.prepare(view).relock)
        assertFalse(stage.prepare(view).relock)
        Files.delete(project.resolve("app/parts/row.blood"))
        assertFalse(stage.prepare(view).relock)
        assertFalse(copy.resolve("app/parts/row.blood").exists())
        file("app/package.blood", "Package { name: \"other\" }")
        assertTrue(stage.prepare(view).relock)
        assertFalse(copy.resolve("labels").toFile().walk().any { it.isFile })
    }

    @Test fun `a Model gets the exports that carry its state`() {
        shop()
        file("app/parts/row.blood", "namespace shop.ui\nstruct Row {}\n")
        val view = file("app/list.blood", "namespace shop.ui\nstruct Model { rows: Vec<Row> }\n")
        val state = stage.prepare(view).state!!.readText()
        assertTrue("namespace shop.ui\n" in state)
        assertTrue("@derive impl std.Json for shop.ui.Model;\n@derive impl std.Json for shop.ui.Row;" in state, state)
    }

    @Test fun `a file whose package cannot be resolved is built alone`() {
        val view = shop()
        file("app/package.blood", "Package { name: \"shop\", deps: [Dep { name: \"x\", source: .Path { path: \"../gone\" } }] }")
        val plan = stage.prepare(view)
        assertEquals("preview", plan.entry)
        assertTrue("gone" in plan.note)
        assertTrue("\nnamespace preview\n" in copy.resolve("list.blood").readText())
    }
}
