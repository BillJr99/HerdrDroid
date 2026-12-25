package com.billmongan.herdrdroid.ui

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardSnapshot
import com.billmongan.herdrdroid.diag.BenchMark
import com.billmongan.herdrdroid.diag.benchChecks
import com.billmongan.herdrdroid.diag.parseBenchFailures
import com.billmongan.herdrdroid.holdReconnectForTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 2.2.20 (hd2220-bench-report): bench screen preloads pending checks, runs safe diagnostics only,
 * guides manual checks, preserves state across recreate, and shares a redacted report only on user action.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class BenchMode2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private var now = 0L

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    private fun openBench() {
        val v = rule.runOnUiThread { AppViewModel(app).also { it.holdReconnectForTest() } }
        vm = v
        rule.setContent { BenchScreen(v, Screen.Settings(Screen.Home), clock = { now }, server = "srv") }
    }

    @Test fun everyCheckIsPreloadedAsUnrunWithScreenAndPassLine() {
        openBench()
        rule.onNodeWithText("Bench mode").assertIsDisplayed()
        rule.onNodeWithTag("bench-run").assertIsDisplayed()
        rule.onNodeWithTag("bench-share").assertIsDisplayed()
        for (c in benchChecks) {
            rule.onNodeWithTag("bench-${c.id}").performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag("bench-${c.id}-mark").assertTextEquals("Mark: ${c.let { "UNRUN" }}")
            rule.onNodeWithTag("bench-${c.id}-screen").assertTextEquals("Screen: ${c.screen}")
            rule.onNodeWithTag("bench-${c.id}-pass").assertTextEquals("Pass: ${c.pass}")
        }
        rule.onNodeWithTag("bench-summary").assertTextEquals("Pass 0 · Fail 0 · Unavailable 0 · Unrun 12 · Time 0s · Elapsed 0s")
    }

    @Test fun runBenchTestsRunsSafeDiagnosticsOnlyAndKeepsManualPending() {
        openBench()
        rule.onNodeWithTag("bench-run").performScrollTo().performClick()
        rule.waitForIdle()
        // Manual pending release checks remain unrun.
        for (id in listOf("B01", "B02", "B03", "B04", "B05", "B06", "B07", "B08", "B09", "B10")) {
            rule.onNodeWithTag("bench-$id-mark").performScrollTo().assertTextEquals("Mark: UNRUN")
        }
        // Automated diagnostics are recorded.
        rule.onNodeWithTag("bench-A01-mark").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("bench-A02-mark").performScrollTo().assertIsDisplayed()
    }

    @Test fun manualMarkRecordsTimeAndCanBeCleared() {
        openBench()
        rule.onNodeWithTag("bench-B01-start").performScrollTo().performClick()
        now = 42_000
        rule.onNodeWithTag("bench-B01-PASS").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B01-mark").assertTextEquals("Mark: PASS")
        rule.onNodeWithTag("bench-B01-time").assertTextEquals("Time: 42s")
        rule.onNodeWithTag("bench-summary").assertTextEquals("Pass 1 · Fail 0 · Unavailable 0 · Unrun 11 · Time 42s · Elapsed 0s")
        rule.onNodeWithTag("bench-B01-PASS").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B01-mark").assertTextEquals("Mark: UNRUN")
    }

    @Test fun unavailableIsDistinctFromFailAndUnrun() {
        openBench()
        rule.onNodeWithTag("bench-B02-UNAVAILABLE").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B02-mark").assertTextEquals("Mark: UNAVAILABLE")
        rule.onNodeWithTag("bench-B03-FAIL").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B03-mark").assertTextEquals("Mark: FAIL")
        rule.onNodeWithTag("bench-summary").assertTextEquals("Pass 0 · Fail 1 · Unavailable 1 · Unrun 10 · Time 0s · Elapsed 0s")
    }

    @Test fun shareIsUserInitiatedAndRedacted() {
        openBench()
        rule.onNodeWithTag("bench-B01-PASS").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B02-FAIL").performScrollTo().performClick()
        rule.onNodeWithTag("bench-share").performScrollTo().performClick()
        val started = rule.runOnIdle { shadowOf(app).nextStartedActivity }
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        @Suppress("DEPRECATION") val send = started.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        val text = send.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        assertTrue(text, text.contains("HERDRDROID BENCH REPORT version="))
        assertTrue(text, text.contains("B01 PASS"))
        assertTrue(text, text.contains("B02 FAIL"))
        assertTrue(text, text.contains("elapsed="))
        assertFalse(text, text.contains("pane "))
        assertFalse(text, text.contains("https://"))
        assertFalse(text, text.contains("@"))
        assertFalse(text, text.contains("/Users/"))
    }

    @Test fun aFailedRowOffersFileCardAndBuildsADraft() {
        openBench()
        rule.onNodeWithTag("bench-B01-FAIL").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B01-file").performScrollTo().performClick()
        rule.runOnIdle {
            val draft = vm!!.benchDraft
            assertNotNull(draft)
            assertEquals("srv", draft!!.server)
            assertTrue(draft.fields.optString("title").contains("HerdrDroid bench B01"))
            // The screen comes from the known check, not from any report text.
            assertTrue(draft.fields.optString("resume_notes").contains("screen=Chat"))
            assertEquals(Screen.Board, vm!!.screen)
        }
    }

    @Test fun filingADuplicateOpensTheCachedCardNotADraft() {
        openBench()
        val card = BoardCard(JSONObject().put("id", "c1").put("title", "HerdrDroid bench B01 failed on 2.2.20").put("status", "backlog"))
        rule.runOnIdle {
            vm!!.boardStore.connected("srv", "store")
            vm!!.boardStore.snapshot("srv", BoardSnapshot(null, listOf(card)))
        }
        rule.onNodeWithTag("bench-B01-FAIL").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B01-file").performScrollTo().performClick()
        rule.runOnIdle {
            assertNull(vm!!.benchDraft)
            assertEquals("srv" to "c1", vm!!.benchExisting)
            assertTrue(vm!!.benchNotice.orEmpty().contains("Already on the board"))
        }
    }

    @Test fun aNewDraftAfterADuplicateDoesNotReopenTheEarlierCard() {
        openBench()
        val card = BoardCard(JSONObject().put("id", "c1").put("title", "HerdrDroid bench B01 failed on 2.2.20").put("status", "backlog"))
        rule.runOnIdle {
            vm!!.boardStore.connected("srv", "store")
            vm!!.boardStore.snapshot("srv", BoardSnapshot(null, listOf(card)))
        }
        rule.onNodeWithTag("bench-B01-FAIL").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B01-file").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals("srv" to "c1", vm!!.benchExisting)
            vm!!.fileBenchCheck("srv", benchChecks.first { it.id == "B02" }, 3L, "answer not delivered")
        }
        rule.runOnIdle {
            assertNotNull(vm!!.benchDraft)
            assertNull(vm!!.benchExisting)
        }
    }

    @Test fun aQueuedDuplicateThenNewDraftClearsTheStaleMatch() {
        openBench()
        val card = BoardCard(JSONObject().put("id", "c1").put("title", "HerdrDroid bench B01 failed on 2.2.20").put("status", "backlog"))
        rule.runOnIdle {
            vm!!.boardStore.connected("srv", "store")
            vm!!.boardStore.snapshot("srv", BoardSnapshot(null, listOf(card)))
        }
        rule.onNodeWithTag("bench-B01-FAIL").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B01-file").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals("srv" to "c1", vm!!.benchExisting)
            vm!!.boardStore.queueCreate("srv", JSONObject().put("title", "HerdrDroid bench B02 failed on 2.2.20"))
            vm!!.fileBenchCheck("srv", benchChecks.first { it.id == "B02" }, 3L, "answer not delivered")
        }
        rule.runOnIdle { assertNull(vm!!.benchExisting) }
    }

    @Test fun anIncomingBenchShareClearsTheStaleMatch() {
        openBench()
        val card = BoardCard(JSONObject().put("id", "c1").put("title", "HerdrDroid bench B01 failed on 2.2.20").put("status", "backlog"))
        rule.runOnIdle {
            vm!!.boardStore.connected("srv", "store")
            vm!!.boardStore.snapshot("srv", BoardSnapshot(null, listOf(card)))
            vm!!.fileBenchCheck("srv", benchChecks.first { it.id == "B01" }, 3L, "manual fail")
        }
        rule.runOnIdle {
            assertEquals("srv" to "c1", vm!!.benchExisting)
            vm!!.receiveShare(
                com.billmongan.herdrdroid.diag.benchReport(
                    "2.2.20", true, mapOf("B02" to com.billmongan.herdrdroid.diag.BenchMark.Failed), emptyMap(), emptyMap(), 1L,
                ), null,
            )
        }
        rule.runOnIdle {
            assertNotNull(vm!!.benchShare)
            assertNull(vm!!.benchExisting)
        }
    }

    @Test fun aSharedBenchReportOffersFilingAndAnOrdinaryShareStillWorks() {
        openBench()
        val report = com.billmongan.herdrdroid.diag.benchReport(
            "2.2.20", true, mapOf("B01" to com.billmongan.herdrdroid.diag.BenchMark.Failed), emptyMap(), emptyMap(), 1L,
        )
        rule.runOnIdle { vm!!.receiveShare(report, null) }
        assertTrue(vm!!.benchShare!!.map { it.id } == listOf("B01"))
        assertNull(vm!!.pendingShare)
        rule.runOnIdle { vm!!.receiveShare("just a note", null) }
        assertNull(vm!!.benchShare)
        assertTrue(vm!!.pendingShare?.text == "just a note")
    }

    /**
     * 2.2.20 (hd2220-bench-filing): a manual mark and its timing survive the Compose saveable
     * restoration, and restoring a bench state submits no share and no Board card.
     */
    @Test fun aManualMarkAndTimingSurviveStateRestorationAndSubmitNothing() {
        openBench()
        rule.onNodeWithTag("bench-B01-start").performScrollTo().performClick()
        now = 42_000
        rule.onNodeWithTag("bench-B01-PASS").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B01-mark").assertTextEquals("Mark: PASS")
        rule.onNodeWithTag("bench-B01-time").assertTextEquals("Time: 42s")

        val saver = benchStateSaver()
        val scope = object : androidx.compose.runtime.saveable.SaverScope {
            override fun canBeSaved(value: Any) = true
        }
        val saved = saver.run {
            scope.save(
                mutableStateMapOf<String, BenchRunState>().apply {
                    benchChecks.forEach { put(it.id, BenchRunState()) }
                    put("B01", BenchRunState(BenchMark.Passed, 42L, null, "manual pass"))
                }
            )
        }
        val restored = checkNotNull(saver.restore(checkNotNull(saved)))
        assertEquals(BenchMark.Passed, restored["B01"]?.mark)
        assertEquals(42L, restored["B01"]?.seconds)
        assertEquals("manual pass", restored["B01"]?.evidence)
        assertEquals(benchChecks.size, restored.size)

        rule.runOnIdle {
            assertNull(vm!!.pendingShare)
            assertNull(vm!!.benchDraft)
            assertNull(vm!!.benchShare)
            assertTrue(vm!!.boardStore.state.value.values.all { it.edits.isEmpty() })
        }
    }

    /**
     * 2.2.20 (hd2220-bench-filing): a live BenchScreen restores a real manual mark and its timing
     * through the Compose state restoration tester, and restoration submits nothing.
     */
    @Test fun aLiveBenchScreenRestoresAManualMarkAndTimingAndSubmitsNothing() {
        val v = rule.runOnUiThread { AppViewModel(app).also { it.holdReconnectForTest() } }
        vm = v
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        restoration.setContent { BenchScreen(v, Screen.Settings(Screen.Home), clock = { now }, server = "srv") }
        rule.onNodeWithTag("bench-B01-start").performScrollTo().performClick()
        now = 42_000
        rule.onNodeWithTag("bench-B01-PASS").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B01-mark").assertTextEquals("Mark: PASS")
        rule.onNodeWithTag("bench-B01-time").assertTextEquals("Time: 42s")

        rule.runOnUiThread { restoration.emulateSavedInstanceStateRestore() }
        rule.waitForIdle()

        rule.onNodeWithTag("bench-B01-mark").assertTextEquals("Mark: PASS")
        rule.onNodeWithTag("bench-B01-time").assertTextEquals("Time: 42s")
        rule.runOnIdle {
            assertNull(vm!!.pendingShare)
            assertNull(vm!!.benchDraft)
            assertNull(vm!!.benchShare)
            assertTrue(vm!!.boardStore.state.value.values.all { it.edits.isEmpty() })
        }
    }

    @Test fun backReturnsToSettings() {
        openBench()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.runOnIdle { assertEquals(Screen.Settings(Screen.Home), vm!!.screen) }
    }

    @Test fun shareDialogTagsAreUniquePerSourceAndSection() {
        val failures = listOf(
            com.billmongan.herdrdroid.diag.BenchFailure("Lodestone", "B02", "bench", "", 1L, "a", "v", "b"),
            com.billmongan.herdrdroid.diag.BenchFailure("Lodestone", "B02", "pending", "", 2L, "b", "v", "b"),
        )
        rule.setContent {
            BenchShareDialog(failures, listOf("srv" to "Server"), onFile = { _, _ -> }, onDismiss = {})
        }
        rule.onNodeWithTag("bench-share-file-Lodestone-bench-B02").assertExists()
        rule.onNodeWithTag("bench-share-file-Lodestone-pending-B02").assertExists()
    }

    @Test fun markButtonsSayWhichCheckAndMarkTheySet() {
        openBench()
        val c = benchChecks.first()
        rule.onNodeWithContentDescription("Mark ${c.id} ${c.title} as pass").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("Mark ${c.id} ${c.title} as fail").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("Mark ${c.id} ${c.title} as unavailable").performScrollTo().assertIsDisplayed()
    }
}
