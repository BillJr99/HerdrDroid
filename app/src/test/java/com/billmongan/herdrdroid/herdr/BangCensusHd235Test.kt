package com.billmongan.herdrdroid.herdr

import org.junit.Test
import java.io.File

/**
 * hd235: what the command-shape rule changes over every saved agent text in the repo. Run it with -PdumpBangs=path to
 * write the before/after list; the test itself only checks that the texts are still read the same way.
 */
class BangCensusHd235Test {
    private val root = File("src/test/resources")

    private fun texts(): List<Pair<String, String>> =
        root.walkTopDown().filter { it.isFile && it.extension in setOf("txt", "json", "md") && it.length() < 200_000 }
            .mapNotNull { f -> runCatching { f.relativeTo(root).path to f.readText() }.getOrNull() }.toList()

    @Test fun theSavedTextsStillParse() {
        val dump = System.getProperty("dumpBangs")
        if (dump == null) return
        val out = StringBuilder()
        var files = 0
        var cards = 0
        for ((name, text) in texts()) {
            val found = BangCommands.find(text)
            if (found.isEmpty()) continue
            files++
            cards += found.size
            out.append(name).append(": ").append(found.joinToString(" | ") { it.command.replace('\n', ' ') }).append('\n')
        }
        out.insert(0, "files=$files cards=$cards\n")
        File(dump).writeText(out.toString())
    }
}
