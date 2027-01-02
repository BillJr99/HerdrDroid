package com.billmongan.herdrdroid

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.store.VaultLocked
import com.billmongan.herdrdroid.herdr.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClaudeDraftStoreTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("composer-drafts", Context.MODE_PRIVATE)
    private val seal = DraftSeal.seal
    private val open = DraftSeal.open
    private val store = ClaudeDraftStore(context)
    private val words = "Size: Large\nColor: 青\n  keep my spaces  "

    @Before fun fakeVault() {
        prefs.edit().clear().commit()
        DraftSeal.seal = { it.reversedArray() }
        DraftSeal.open = { it.reversedArray() }
    }

    @After fun restore() {
        DraftSeal.seal = seal
        DraftSeal.open = open
        prefs.edit().clear().commit()
    }

    @Test fun restartKeepsWordsOnlyAndScopesEachRevisionToOnePane() {
        assertTrue(store.put("a|b", "c", "first"))
        assertTrue(store.put("a", "b|c", "second"))
        assertTrue(store.put("a|b", "c", words))
        val restored = ClaudeDraftStore(context)
        assertEquals(words, restored.get("a|b", "c"))
        assertEquals("second", restored.get("a", "b|c"))
        assertNull(restored.get("other", "c"))
        assertTrue(restored.clear("a|b", "c"))
        assertNull(store.get("a|b", "c"))
        assertEquals("second", store.get("a", "b|c"))
    }

    @Test fun sealedCopyCannotMoveBetweenPanes() {
        store.put("s", "one", words)
        val first = prefs.all.entries.single()
        assertFalse(first.value.toString().contains("Large"))
        store.put("s", "two", "another")
        val other = prefs.all.keys.single { it != first.key }
        prefs.edit().putString(other, first.value as String).commit()
        assertNull(store.get("s", "two"))
        prefs.edit().putString(other, "broken").commit()
        assertNull(store.get("s", "two"))
        assertEquals(words, store.get("s", "one"))
    }

    @Test fun lockedVaultPreservesLastCopyWithoutPlaintextFallback() {
        store.put("s", "p", words)
        val previous = prefs.all.toMap()
        DraftSeal.seal = { throw VaultLocked(IllegalStateException()) }
        DraftSeal.open = { throw VaultLocked(IllegalStateException()) }
        assertFalse(store.put("s", "p", "replacement"))
        assertTrue(runCatching { store.get("s", "p") }.exceptionOrNull() is VaultLocked)
        assertEquals(previous, prefs.all)
    }

    @Test fun killedWithUnsentPicksRestoresOnlyForSameCallSessionAndOptions() {
        val options = listOf(StructuredOption("Red"), StructuredOption("Blue"))
        val steps = listOf(StructuredStep("Colors", "Which?", options, true), StructuredStep("Size", "Size?", options))
        val ask = StructuredQuestion("call", "Which?", options, true, true, steps, realCallId = true)
        val occupant = Occupant("p", "t", "w", "claude", "/", "terminal", "session")
        val binding = listOf(Any(), occupant, listOf("Colors", "Size", "Review"))
        val plan = AnswerPlan(ask, binding, 0)
        plan.checks(0, listOf("Blue"))
        plan.go(1, 0)
        plan.type(1, "another\nanswer")
        plan.submit()
        assertTrue(store.put("s", "p", plan.savedPicks()))
        val saved = checkNotNull(ClaudeDraftStore(context).get("s", "p"))
        val fresh = listOf(Any(), occupant, binding.last())
        val restored = checkNotNull(returnedPicks(saved, ask, fresh, 0))
        assertEquals(plan.answers, restored.answers)
        assertEquals(plan.typed, restored.typed)
        assertTrue(restored.confirmed.isEmpty())
        assertTrue(restored.returned.isNotEmpty())
        assertFalse(restored.submitting)
        assertNull(restored.start())
        assertNull(returnedPicks(saved, ask.copy(callId = "other"), fresh, 0))
        assertNull(returnedPicks(saved, ask.copy(realCallId = false), fresh, 0))
        assertNull(returnedPicks(saved, ask.copy(steps = listOf(steps.first().copy(options = options.reversed()), steps.last())), fresh, 0))
        assertNull(returnedPicks(saved, ask, listOf(Any(), occupant.copy(sessionId = "other"), binding.last()), 0))
        assertEquals(plan.words(), savedWords(saved))
        assertTrue(restored.restore(0))
        assertEquals(listOf("Blue"), restored.start()?.answer)
        assertFalse(restored.submitting)
    }
}
