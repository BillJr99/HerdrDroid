package com.billmongan.herdrdroid

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.store.VaultLocked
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
}
