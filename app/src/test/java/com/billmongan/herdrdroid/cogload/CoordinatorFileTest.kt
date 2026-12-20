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

    @Test fun readme() {
        val doc = listOf(File("../README.md"), File("README.md")).first { it.exists() }.readText()
        val sample = doc.substringAfter("### Coordinator\n").substringAfter("```json\n").substringBefore("```")
        assertEquals("agent-a", readCoordinator(sample)?.name)
    }
}
