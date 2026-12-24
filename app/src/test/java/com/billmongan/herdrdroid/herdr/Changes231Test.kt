package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 2.3.1: the reply about an agent's changes, what is hidden in it, and the comments' one message. */
class Changes231Test {
    private fun file(id: String = "YQ==", part: ChangePart = ChangePart.CHANGED) = ChangedFile(part, "M", id, "src/a b.kt", added = 1, removed = 1)

    @Test fun theListKeepsEveryStateAndSaysWhatIsNotKnown() {
        val l = Changes.list("""{"ok":true,"root":"/work","branch":"main","commit":"abc1234","more":true,"notes":["n"],"files":[
            {"part":"staged","code":"R","id":"Yg==","path":"b","from":"YQ==","was":"a","add":0,"del":0},
            {"part":"changed","code":"M","id":"Yg==","path":"b","add":3,"del":1,"filter":true},
            {"part":"changed","code":"M","id":"cw==","path":"lib","kind":"submodule","repo":"eA=="},
            {"part":"untracked","code":"?","id":"bg==","path":"n.bin","kind":"binary"},
            {"part":"untracked","code":"?","id":"aw==","path":"k.pem","secret":true},
            {"part":"later","code":"?","id":"aw==","path":"x"}]}""")
        assertEquals(listOf("Renamed", "Edited", "Submodule at another commit", "New", "New"), l.files.map { it.what })
        assertEquals(listOf("+0 −0", "+3 −1", null, "binary", "lines not counted"), l.files.map { it.lines })
        assertEquals(5, l.files.map { it.key }.toSet().size)
        assertTrue(l.more && l.files[1].filter && l.files[4].secret)
        assertEquals("a", l.files[0].was)
        assertEquals(listOf("n"), l.notes)
        assertNull(Changes.list("""{"ok":true,"root":"/work","branch":"","commit":"","files":[]}""").commit)
    }

    @Test fun aRefusalIsItsReason() {
        for ((json, why) in listOf("""{"ok":false,"why":"This folder is not a Git repository."}""" to "This folder is not a Git repository.", "Welcome!" to "The server's answer could not be read.")) {
            try { Changes.list(json); fail() } catch (e: HerdrError) { assertEquals(why, e.message) }
        }
    }

    private fun diff(vararg lines: Pair<String, String>) =
        Changes.diff(org.json.JSONObject().put("ok", true).put("lines", org.json.JSONArray(lines.map { org.json.JSONArray(listOf(it.first, 1, 1, it.second)) })).toString()).lines.map { it.text }

    @Test fun secretsInTheLinesAreHiddenAndEveryLineKeepsItsPlace() {
        val dashes = "-----"
        val body = "A1b2".repeat(16)
        val out = diff("@" to "@@ -1 +1 @@", " " to body, " " to "-----END RSA PRIVATE KEY-----", "+" to "password = \"hunter2hunter2\"",
            "+" to "$dashes${"BEGIN"} PRIVATE KEY$dashes", "+" to "short", "-" to "tail==", "+" to "-----END PRIVATE KEY-----", " " to "val x = 1",
            "+" to "$dashes${"BEGIN"} PRIVATE KEY$dashes", "@" to "@@ -9 +9 @@", " " to "after")
        assertEquals(12, out.size)
        val all = out.joinToString("\n")
        for (s in listOf(body, "hunter2", "short", "tail==")) assertFalse(s, s in all)
        assertEquals("val x = 1", out[8])
        assertEquals("after", out[11])
    }

    @Test fun allCommentsAreOneMessageWithFileLineAndQuote() {
        val f = file()
        val list = listOf(
            LineComment(f.key, f.path, 12, false, "  val x = 1", " Why not 2? "),
            LineComment(f.key, f.path, 3, true, "", "Keep this."),
            LineComment(f.key, f.path, 4, false, "y".repeat(500), "Too long."),
        )
        assertEquals("""
            My comments on your changes:

            1. src/a b.kt, line 12
            > val x = 1
            Why not 2?

            2. src/a b.kt, line 3 before the change (removed)
            > (empty line)
            Keep this.

            3. src/a b.kt, line 4
            > ${"y".repeat(200)}…
            Too long.
        """.trimIndent(), Changes.message(list))
    }

    @Test fun aCommentBelongsToItsLineOnlyWhileTheLineIsTheSame() {
        val f = file()
        val c = LineComment(f.key, f.path, 2, false, "new", "t")
        assertTrue(c.isOn(f, DiffLine('+', 0, 2, "new")))
        assertFalse(c.isOn(f, DiffLine('-', 2, 0, "new")))
        assertFalse(c.isOn(f, DiffLine('+', 0, 2, "newer")))
        assertFalse(c.isOn(f.copy(part = ChangePart.STAGED), DiffLine('+', 0, 2, "new")))
        assertFalse(DiffLine('@', 0, 0, "@@").takesComment)
    }

    @Test fun commentsAreSavedChangedAndTakenOutByPlace() {
        val saved = HashMap<String, String>()
        fun store() = ChangeComments(saved::get) { k, v -> if (v == null) saved.remove(k) else saved[k] = v }
        val a = LineComment("f", "a \"q\"\nb", 1, true, "é", "one")
        val b = a.copy(line = 2, text = "two")
        store().apply { put("s|p|/w", a); put("s|p|/w", b); put("s|p2|/w", b); put("s|p|/w", a.copy(text = "uno")) }
        assertEquals(listOf(a.copy(text = "uno"), b), store().of("s|p|/w"))
        store().apply { remove("s|p|/w", listOf(a, b)); assertEquals("one that was changed since stays", listOf(a.copy(text = "uno")), of("s|p|/w")) }
        store().put("s|p|/w", a.copy(text = " "))
        assertEquals(setOf("s|p2|/w"), saved.keys)
        saved["bad"] = "{"
        assertEquals(emptyList<LineComment>(), store().of("bad"))
    }
}
