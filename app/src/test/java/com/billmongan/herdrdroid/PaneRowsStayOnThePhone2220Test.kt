package com.billmongan.herdrdroid

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.20: the app may read every pane as long as no agent is given that text. The rows read ahead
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

    /** Every name the rows go by, from the store to the composables that draw them. A new name shows up as a changed line here. */
    private val names = Regex("""\b(paneReader|PaneReader|PaneScreens?|PaneNews|cachedPaneRows|rowsSeenAbove|rowsAbove|ensurePaneReader|sendKeyOnceLive|openingPanePreview|streamedPreview|prefetchedPaneText|openCardText|openingPreview|heldRows|seenAbove|heldScreen|screenHeight|provingRows|frozenRows|terminalText|wholeQuestionFor|KeptScreens|toKeep|saveScreens|loadScreens|Glance|GlanceScreen|glance|glanceOf|savedQuestion)\b""")
    private val drawnNames = Regex("""\b(screenText|scrollingScreenText|readingText)\b|\bTerminalView\(text|liveTail\(text|ChatView\(displayTail|\bvisibleTail\b""")

    /**
     * The list is `pane-rows-uses.txt` in the test resources. Before adding a line there, check that it only draws the rows or
     * compares them: no message, relay, share, log, diagnostics, saved file, or decision about what is sent. The one saved file is
     * the sealed copy of 2.2.33 ([theOnlySavedCopyIsTheSealedOne]).
     */
    @Test fun everyUseOfTheRowsIsKnown() {
        val known = javaClass.classLoader!!.getResource("pane-rows-uses.txt")!!.readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }.toSet()
        val now = uses(names) + uses(drawnNames).filter { it.startsWith("ui/AgentScreen.kt: ") }
        assertEquals("new uses to look at", emptySet<String>(), now - known)
        assertEquals("uses that are gone", emptySet<String>(), known - now)
    }

    @Test fun whatIsDrawnFromThemIsNotSentOrSaved() {
        val drawn = uses(Regex("""\bheldRows\b"""))
        val sends = Regex("""\b(send|queue|paste|share|relay|attach|persist|note|copy)\w*\(""", RegexOption.IGNORE_CASE)
        // The three that name a sender give it the rows only to compare them with the live screen, or send nothing and say so.
        val compared = Regex("""vm\.sendKeyOnceLive\(paneId, heldRows, |vm\.noteInputRefusal\(it, paneId, com\.billmongan\.herdrdroid\.HELD_KEY_REFUSAL\)""")
        assertEquals(emptyList<String>(), drawn.filter { sends.containsMatchIn(it) && !compared.containsMatchIn(it) })
        // The only text a key pressed on them can send is the key, after a live frame.
        val store = File(root, "AppViewModelPaneStream.kt").readText().substringAfter("fun AppViewModel.sendKeyOnceLive(").substringBefore("\n}\n")
        assertEquals(listOf("sendTerminalKeys(paneId, frame, key)"), Regex("""\bsend\w*\([^)]*\)""").findAll(store).map { it.value }.toList())
        val uses = store.substringAfter("{").lines().map(String::trim).filter { "shown" in it && !it.startsWith("//") }
        assertEquals("counted and compared, nothing else", listOf(
            "val least = screenHeight(sid, paneId) ?: shown.lines().size",
            "if (frame != null && com.billmongan.herdrdroid.herdr.sameRows(shown, frame.text, least, frame.live.agent)) {",
        ), uses)
        assertTrue(drawn.all { it.startsWith("ui/AgentScreen.kt: ") })
        // What the app saves about a screen comes from a live read, never from the rows kept before it.
        val seen = uses(Regex("""\bnoteScreenSeen\(""")).filter { it.startsWith("ui/") }
        assertTrue("$seen", seen.isNotEmpty() && seen.all { "if (terminalFrame != null) vm.noteScreenSeen(" in it })
    }

    /** 2.2.33: the last screens are kept on the phone, sealed as the chats are, to show while the app connects. */
    @Test fun theOnlySavedCopyIsTheSealedOne() {
        assertEquals(setOf("AppViewModelKeptScreens.kt: val screens = paneReader.screens.toKeep(sid)"), uses(Regex("""\btoKeep\(""")))
        assertEquals(setOf("AppViewModelKeptScreens.kt: if (sid !in deletedServers) chatStore?.saveScreens(sid, KeptScreens.encode(panes, screens, wall, elapsed))",
            "transcript/ChatCache.kt: @Synchronized fun saveScreens(serverId: String, json: String): Boolean ="), uses(Regex("""\bsaveScreens\(""")))
        val save = File(root, "transcript/ChatCache.kt").readText().substringAfter("fun saveScreens(").substringBefore("\n\n")
        assertTrue("sealed, and bound to its server", "swapIn(screensFile(serverId), json.toByteArray(Charsets.UTF_8), aad(serverId, \"\", \"screens\"))" in save)
        for (f in listOf("AppViewModelKeptScreens.kt", "ui/Glance.kt", "WaitingPreview.kt")) {
            val text = File(root, f).readText()
            for (bad in listOf("DiagLog", "Log.", "java.io", "SharedPreferences", "Notify", "Clipboard", "runWrite", "sendKey", "giveCardAnswer", "clickable"))
                assertTrue("$f uses $bad", bad !in text)
        }
    }

    @Test fun theStoreItselfLogsAndSavesNothing() {
        for (f in store) {
            val text = File(root, f).readText()
            for (bad in listOf("DiagLog", "Log.", "java.io", "SharedPreferences", "chatStore", "Notify", "Clipboard", "runWrite"))
                assertTrue("$f uses $bad", bad !in text)
        }
    }
}
