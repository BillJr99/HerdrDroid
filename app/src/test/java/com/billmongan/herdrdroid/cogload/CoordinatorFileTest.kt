package com.billmongan.herdrdroid.cogload

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CoordinatorFileTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun pane(id: String, label: String) = Pane(id, "t", "w", "agent", Status.IDLE, "", "", tabLabel = label)
    private val panes = listOf(pane("1", "agent-a"), pane("2", "agent-b"))

    @Test fun readAndResolve() {
        for (raw in listOf("", "{", """{"version":2}""", """{"version":1,"coordinator":"a b"}"""))
            assertNull(readCoordinator(raw))
        val file = readCoordinator("""{"version":1,"coordinator":"agent-b","pane_id":"1"}""")!!
        assertEquals(emptyList<String>(), file.order)
        assertEquals(95, file.percent)
        assertEquals("2", file.target(panes)?.id)
        assertNull(file.target(panes.take(1)))
        assertNull(file.copy(paused = true).target(panes))
        val names = ('a'..'e').map { "agent-$it" }
        for (order in listOf(emptyList(), names)) {
            val raw = """{"version":1,"settings":{"order":${org.json.JSONArray(order)}}}"""
            assertEquals(order, readCoordinator(raw)?.order)
        }
    }

    @Test fun publicWorkOnlyIsOffUnlessTheFileSaysSoClearly() {
        assertEquals(emptyList<String>(), readCoordinator("""{"version":1,"settings":{"order":["agent-a"]}}""")?.publicOnly)
        assertEquals(listOf("agent-b"), readCoordinator("""{"version":1,"settings":{"public_only":["agent-b"]}}""")?.publicOnly)
        // One that can't be read never counts as "nobody is limited".
        for (bad in listOf(""""agent-b"""", """["agent-b","agent-b"]""", """[1]""", "null"))
            assertNull(bad, readCoordinator("""{"version":1,"settings":{"public_only":$bad}}"""))
    }

    @Test fun publicWorkOnlyIsWrittenAndEveryOtherFieldStays() {
        val home = java.nio.file.Files.createTempDirectory("coordinator").toFile()
        val file = File(home, ".herdrdroid/coordinator.json").apply { parentFile!!.mkdirs() }
        file.writeText("""{"version":1,"coordinator":"agent-a","mine":{"x":1},"settings":{"order":["agent-a","agent-b"],"later":true}}""")
        fun run(patch: String): String {
            val p = ProcessBuilder("python3", "-I", "-B", "-c", coordinatorScript).apply { environment()["HOME"] = home.path }.start()
            p.outputStream.use { it.write(patch.toByteArray()) }
            return p.inputStream.bufferedReader().readText().trim().also { assertEquals(0, p.waitFor()) }
        }
        try {
            assertEquals(listOf("agent-b"), readCoordinator(run("""{"public_only":["agent-b"]}"""))?.publicOnly)
            assertEquals(listOf("agent-b"), readCoordinator(run("""{"handoff_percent":90}"""))?.publicOnly)
            val saved = org.json.JSONObject(file.readText())
            assertEquals(1, saved.getJSONObject("mine").getInt("x"))
            assertTrue(saved.getJSONObject("settings").getBoolean("later"))
            assertEquals(listOf("agent-a", "agent-b"), readCoordinator(file.readText())?.order)
            assertEquals("null", run("""{"public_only":["a b"]}"""))
            assertEquals("a refused change leaves the file", listOf("agent-b"), readCoordinator(file.readText())?.publicOnly)
            assertEquals("and it goes off again", emptyList<String>(), readCoordinator(run("""{"public_only":[]}"""))?.publicOnly)
        } finally { home.deleteRecursively() }
    }

    @Test fun readme() {
        val doc = listOf(File("../README.md"), File("README.md")).first { it.exists() }.readText()
        val sample = doc.substringAfter("### Coordinator\n").substringAfter("```json\n").substringBefore("```")
        assertEquals("agent-a", readCoordinator(sample)?.name)
        assertEquals(listOf("agent-b"), readCoordinator(sample)?.publicOnly)
    }
}
