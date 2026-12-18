package com.billmongan.herdrdroid

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.20 (Bill: the app may read every pane "as long as it doesn't forward that data to an agent"): the rows read ahead
 * are drawn on the phone and go nowhere else. Every line of the app that touches them is listed here, so a new use,
 * such as a message, a relay, a log or a saved file, fails this test until someone has looked at it.
 */
class PaneRowsStayOnThePhone2220Test {
    private val root = listOf("src/main/java/com/billmongan/herdrdroid", "app/src/main/java/com/billmongan/herdrdroid").map(::File).first(File::isDirectory)
    private val store = setOf("herdr/PaneScreens.kt", "AppViewModelPaneStream.kt")
    private fun uses(names: Regex) = root.walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
        val path = f.relativeTo(root).invariantSeparatorsPath
        if (path in store) emptySequence() else f.readLines().asSequence().map(String::trim)
            .filter { names.containsMatchIn(it) && !it.startsWith("import ") && !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") }
            .map { "$path: $it" }
    }.toSet()

    @Test fun everyUseOfTheRowsIsKnown() {
        val known = setOf(
            "AppViewModel.kt: internal val paneReader = PaneReader()",
            "AppViewModel.kt: paneReader.screens.dropServer(server.id)",
            "AppViewModel.kt: paneReader.screens.clear()",
            "AppViewModel.kt: paneReader.stop()",
            "AppViewModel.kt: if (!ensurePaneReader(prefetchConnection)) schedulePanePrefetch(prefetchConnection)",
            // The read-only opening view: nothing can be sent on it.
            "AppViewModel.kt: val connection = paneReader.connection?.takeIf { paneReader.live(now) } ?: return null",
            "AppViewModel.kt: val text = paneReader.screens.get(sid, p)?.viewport?.joinToString(\"\\n\")?.takeIf { it.isNotBlank() && it.length <= 8_192 } ?: return null",
            // Drawn in the agent's own view.
            "ui/AgentScreen.kt: val heldRows = if (terminalFrame == null) vm.cachedPaneRows(paneId) else null",
        )
        assertEquals(known, uses(Regex("""\b(paneReader|PaneReader|PaneScreens?|PaneNews|cachedPaneRows|rowsSeenAbove|rowsAbove|ensurePaneReader)\b""")))
    }

    @Test fun whatIsDrawnFromThemIsNotSentOrSaved() {
        val drawn = uses(Regex("""\bheldRows\b"""))
        val sends = Regex("""\b(send|queue|paste|share|relay|attach|persist|note|copy)\w*\(""", RegexOption.IGNORE_CASE)
        assertEquals(emptyList<String>(), drawn.filter { sends.containsMatchIn(it) })
        assertTrue(drawn.all { it.startsWith("ui/AgentScreen.kt: ") })
    }

    @Test fun theStoreItselfLogsAndSavesNothing() {
        for (f in store) {
            val text = File(root, f).readText()
            for (bad in listOf("DiagLog", "Log.", "java.io", "SharedPreferences", "chatStore", "Notify", "Clipboard", "runWrite"))
                assertTrue("$f uses $bad", bad !in text)
        }
    }
}
