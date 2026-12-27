package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.2.33: the saved messages on the phone. */
@RunWith(AndroidJUnit4::class)
class SavedMessages2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private var kept = "[]"
    private fun store() = SavedMessages({ kept }) { kept = it }
    private val noon = Calendar.getInstance().apply { clear(); set(2026, Calendar.DECEMBER, 22, 12, 0) }.timeInMillis

    @Test fun fillInsTakeTheirValuesAndUnknownOnesStay() {
        val m = SavedMessage("{agent}: check {folder} on {date}, then {{ file }} and {other}")
        assertEquals("Claude: check /srv/app on 2026-12-22, then a.kt and {other}", m.fill("Claude", "/srv/app", noon, mapOf("file" to "a.kt")))
        val open = m.fill(null, "", noon)
        assertEquals("{agent}: check {folder} on 2026-12-22, then {{ file }} and {other}", open)
        assertTrue(SavedMessage.unfilled(open))
        assertFalse(SavedMessage.unfilled("use {other} and { }"))
        assertEquals(listOf("file"), m.blanks)
    }

    @Test fun aValueWithBracesIsNotFilledAgain() =
        assertEquals("{date}", SavedMessage("{{what}}").fill("Claude", "/srv", noon, mapOf("what" to "{date}")))

    @Test fun startsEmptyAndSurvivesARestart() {
        assertTrue(store().all.isEmpty())
        val one = SavedMessage("Run the tests", agent = "claude", server = "srv")
        assertNull(store().save(one))
        assertEquals(listOf(one), store().all)
    }

    @Test fun oldSnippetsAreKeptWithASteadyId() {
        kept = """[{"name":"Review","text":"Review {{file}}"}]"""
        val m = store().all.single()
        assertEquals("Review" to "Review {{file}}", m.name to m.text)
        assertNull(m.agent)
        assertEquals(m.id, store().all.single().id)
    }

    @Test fun editKeepsThePlaceAndOrderCanChange() {
        val s = store()
        val (a, b, c) = listOf("a", "b", "c").map { SavedMessage(it) }
        listOf(a, b, c).forEach { assertNull(s.save(it)) }
        assertNull(s.save(b.copy(text = "b2", name = "")))
        assertEquals(listOf("a", "b2", "c"), s.all.map { it.text })
        assertEquals("b2", s.all[1].name)
        s.swap(a.id, c.id)
        assertEquals(listOf("c", "b2", "a"), store().all.map { it.text })
    }

    @Test fun deleteCanBeUndoneInItsPlace() {
        val s = store()
        val all = listOf("a", "b", "c").map { SavedMessage(it) }.onEach { s.save(it) }
        s.delete(all[1].id)
        assertEquals(listOf("a", "c"), store().all.map { it.text })
        s.undo()
        assertEquals(all, store().all)
        assertNull(s.deleted)
    }

    @Test fun aSecretIsRefusedWithTheReasonInTextOrName() {
        val s = store()
        // Made up here, so no key is written in this file.
        val token = "gh" + "p_" + "aB3dE5gH7jK9mN1pQ3sT5vW7yZ9bC1dE3fG5"
        assertEquals(SavedMessages.SECRET, s.save(SavedMessage("Use $token")))
        assertEquals(SavedMessages.SECRET, s.save(SavedMessage("Fine", name = token)))
        assertEquals(SavedMessages.SECRET, s.save(SavedMessage("/srv/.herdrdroid/secrets/one")))
        assertEquals("[]", kept)
    }

    @Test fun blankRepeatedAndTooLongAreRefused() {
        val s = store()
        assertEquals("There is no text to save.", s.save(SavedMessage(" \n")))
        assertNull(s.save(SavedMessage("Go on")))
        assertEquals("This message is already saved.", s.save(SavedMessage(" Go on ")))
        assertNull(s.save(SavedMessage("Go on", agent = "codex")))
        assertEquals(SavedMessages.TOO_LONG, s.save(SavedMessage("word ".repeat(5_000))))
        assertNull(s.save(SavedMessage("word ".repeat(3_000))))
    }

    @Test fun oneForAnAgentOrServerShowsOnlyThere() {
        val m = SavedMessage("x", agent = "claude", server = "srv")
        assertTrue(m.fits("claude-code", "srv"))
        assertFalse(m.fits("codex", "srv"))
        assertFalse(m.fits("claude", "other"))
        assertFalse(m.fits(null, "srv"))
        assertTrue(SavedMessage("x").fits(null, null))
    }

    @Test fun damagedStorageStartsEmpty() { kept = "{"; assertTrue(store().all.isEmpty()) }
}
