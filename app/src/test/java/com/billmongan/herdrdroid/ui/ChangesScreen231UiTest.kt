package com.billmongan.herdrdroid.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.DraftSeal
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OCCUPANT_REFUSAL
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.ChangeList
import com.billmongan.herdrdroid.herdr.ChangePart
import com.billmongan.herdrdroid.herdr.ChangedFile
import com.billmongan.herdrdroid.herdr.FileDiff
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.KeyWorker
import com.billmongan.herdrdroid.store.Server
import java.util.concurrent.CountDownLatch
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 2.3.1: the Changes screen, with the app's own program run on a real Git folder. At 320dp, since a dialog with a text
 * field never comes to rest in Robolectric when it is wider (robolectric/robolectric#8460).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1400dp")
open class ChangesScreen231UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    // Effects resume on the test's own thread, as they resume on the main thread in the app. By default they go on where the
    // reply was read, and a state written there while the first frame is still drawn can be missed: the list never appeared.
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @get:Rule val rule = createComposeRule(kotlinx.coroutines.test.StandardTestDispatcher())
    @get:Rule val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val server = Server(id = "changes231", name = "C", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private val made = mutableListOf<AppViewModel>()

    @Before fun plainSeal() { DraftSeal.seal = { it }; DraftSeal.open = { it }; app.getSharedPreferences("change-comments", 0).edit().clear().commit() }
    @After fun close() { rule.runOnUiThread { made.forEach { it.clearForTest() } } }

    private val asked = java.util.Collections.synchronizedList(mutableListOf<String>())

    /** Runs the app's command for the changes in a real shell. */
    private inner class Shell : Herdr.Commands {
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if ("changes.py" !in command) return ExecResult(0, "", "")
            val p = ProcessBuilder("sh", "-c", command).start()
            p.outputStream.use { it.write(input) }
            val out = p.inputStream.readBytes().decodeToString()
            return ExecResult(p.waitFor(), out, p.errorStream.readBytes().decodeToString()).also { asked += "exit ${it.exit}, ${it.out.length} characters, ${it.err.takeLast(300)}" }
        }
    }

    private fun sh(dir: File, command: String) {
        val p = ProcessBuilder("sh", "-ec", command).directory(dir).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().decodeToString()
        assertEquals(out, 0, p.waitFor())
    }

    private fun repo(): File = tmp.newFolder("it's work").also {
        sh(it, "git init -q -b main . && printf '1\\n2\\n3\\n' > 'a b.txt' && git add . && git -c user.name=Dev -c user.email=dev@example.com commit -qm start && printf '1\\ntwo\\n3\\n' > 'a b.txt'")
    }

    private fun pane(dir: File, status: Status = Status.WORKING, terminal: String = "t1") =
        Pane("p1", "tab", "w1", "claude", status, "", dir.path, terminalId = terminal, scrollOffset = 0)

    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(v) as MutableState<Any?>).value = value
    }

    private fun vm(dir: File, status: Status = Status.WORKING) = rule.runOnUiThread {
        AppViewModel(app).also { v ->
            made += v
            v.holdReconnectForTest()
            AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }
                .set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, Shell()))
            state(v, "current", server)
            state(v, "link", Link.CONNECTED)
            state(v, "panes", listOf(pane(dir, status)))
            v.screen = Screen.Changes("p1")
        }
    }

    private fun show(v: AppViewModel) = rule.setContent { (v.screen as? Screen.Changes)?.let { ChangesScreen(v, it) } }
    // A server read resumes on Android's main looper after IO, outside the Compose test clock.
    private fun awaitReply(ready: () -> Boolean) = try {
        rule.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            Snapshot.sendApplyNotifications()
            rule.waitForIdle()
            ready()
        }
    } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
        // Seen on a busy machine: say what the screen shows, and which threads wait for what.
        val v = made.last()
        val texts = rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("any") { true }).fetchSemanticsNodes()
            .flatMap { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() } }.map { it.text }
        val waiting = Thread.getAllStackTraces().filterKeys { "Dispatcher" in it.name || "key-store" in it.name || it === Looper.getMainLooper().thread }
        throw AssertionError("The page did not change. It shows $texts; screen ${v.screen}; panes ${v.panes.map { it.id }}; connected ${v.herdr != null}; " +
            "asks $asked.\n" + waiting.entries.joinToString("\n\n") { (t, at) -> t.name + " " + t.state + "\n" + at.take(25).joinToString("\n") }, e)
    }
    private fun waitFor(tag: String) = awaitReply { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(text: String) = awaitReply { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    /** On the screen within the next frames: a change made by the test is laid out one frame after it is composed. */
    private fun shown(tag: String) = rule.waitUntil(5_000) { rule.onNodeWithTag(tag).isDisplayed() }

    @Test fun filesAppearWhileTheKeyStoreIsStillBusy() {
        val v = vm(repo())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val oldInline = KeyWorker.inline
        val oldLimit = KeyWorker.limitMs
        KeyWorker.inline = false
        // Keep the worker blocked until the test releases it, past the 20 s UI deadline.
        KeyWorker.limitMs = 60_000L
        val held = KeyWorker.save { KeyWorker.call { entered.countDown(); release.await() } }
        try {
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            show(v)
            waitForText("a b.txt")
            rule.onNodeWithText("a b.txt").assertIsDisplayed()
            assertEquals(false, held.isCompleted)
        } finally {
            release.countDown()
            try {
                awaitReply { held.isCompleted }
            } finally {
                KeyWorker.limitMs = oldLimit
                KeyWorker.inline = oldInline
            }
        }
    }

    @Test fun aCommentOnALineSurvivesLeavingAndGoesAsOneMessageAfterSend() {
        val dir = repo()
        val v = vm(dir)
        show(v)
        waitForText("a b.txt")
        rule.onNodeWithText("Not staged · 1").assertIsDisplayed()
        rule.onNodeWithText("a b.txt").performClick()
        waitFor("line-+2")
        rule.onNodeWithTag("line-+2").performClick()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithTag("comment-text").performTextInput("Keep the number")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("1 comment").assertIsDisplayed()

        // Another start of the app still has it.
        val again = rule.runOnIdle { AppViewModel(app).also { made += it } }
        val place = com.billmongan.herdrdroid.herdr.ChangeComments.place(server.id, "p1", dir.canonicalPath)
        assertEquals(listOf("Keep the number"), again.changeComments.of(place).map { it.text })

        rule.onNodeWithTag("changes-review").performClick()
        rule.runOnIdle { assertEquals("nothing goes before Send", 0, v.queued.size + v.pendingSends.size) }
        rule.onNodeWithTag("changes-send").performClick()
        rule.runOnIdle {
            assertEquals(listOf("My comments on your changes:\n\n1. a b.txt, line 2\n> two\nKeep the number"), v.queued.map { it.text })
            assertEquals(Screen.Agent("p1"), v.screen)
            assertTrue(v.changeComments.of(place).isEmpty())
        }
    }

    @Test fun anotherAgentInThePaneGetsNothing() {
        val dir = repo()
        val v = vm(dir)
        show(v)
        waitForText("a b.txt")
        rule.onNodeWithText("a b.txt").performClick()
        waitFor("line--2")
        rule.onNodeWithTag("line--2").performClick()
        rule.onNodeWithTag("comment-text").performTextInput("No")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithTag("changes-review").performClick()
        rule.runOnIdle { state(v, "panes", listOf(pane(dir, terminal = "t2"))) }
        rule.onNodeWithTag("changes-send").performClick()
        rule.onNodeWithTag("review-refused").assertTextContains(OCCUPANT_REFUSAL)
        rule.runOnIdle { assertEquals(0, v.queued.size + v.pendingSends.size) }
        // A tap on the comment changes it, also from here.
        rule.onNodeWithText("Keep", substring = true).assertDoesNotExist()
        rule.onNodeWithText("2 before the change (removed)", substring = true).performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("Yes")
        rule.onNodeWithText("Save").performClick()
        rule.runOnIdle { assertEquals(listOf("Yes"), v.changeComments.of(com.billmongan.herdrdroid.herdr.ChangeComments.place(server.id, "p1", dir.canonicalPath)).map { it.text }) }
    }

    @Test fun aFolderWithoutGitSaysSo() {
        show(vm(tmp.newFolder("plain")))
        waitFor("changes-problem")
        rule.onNodeWithTag("changes-problem").assertTextContains("This folder is not a Git repository, so there is no list of changes.")
    }

    @Test fun theListSaysWhatItLeavesOut() {
        val files = listOf(ChangedFile(ChangePart.UNTRACKED, "?", "aw==", "k.pem", secret = true), ChangedFile(ChangePart.STAGED, "R", "Yg==", "b", was = "a", added = 0, removed = 0))
        rule.setContent { ChangedFiles(ChangeList("/work", "main", "abc", files, more = true, notes = listOf("Submodule x: no")), null, emptyList()) {} }
        rule.onNodeWithText("New · may hold a secret, not shown").assertIsDisplayed()
        rule.onNodeWithText("was a").assertIsDisplayed()
        rule.onNodeWithTag("changes-more").assertIsDisplayed()
        rule.onNodeWithText("Submodule x: no").assertIsDisplayed()
    }

    /** 2.3.2: a list with the same row twice closed the app. A folder named twice in .gitmodules gives one. */
    @Test fun whatTheServerNamesTwiceIsShownOnce() {
        val file = """{"part":"changed","code":"M","id":"YQ==","path":"a","repo":"cw=="}"""
        val list = com.billmongan.herdrdroid.herdr.Changes.list("""{"ok":true,"root":"/work","files":[$file,$file],"notes":["Submodule s/: no","Submodule s/: no"]}""")
        rule.setContent { ChangedFiles(list, null, emptyList()) {} }
        rule.onNodeWithText("a").assertIsDisplayed()
        rule.onNodeWithText("Submodule s/: no").assertIsDisplayed()
    }

    @Test fun aCutASecretAndABinaryFileSaySo() {
        var d by mutableStateOf(FileDiff(emptyList(), cut = true))
        val f = ChangedFile(ChangePart.CHANGED, "M", "YQ==", "a", added = 9000, removed = 0, filter = true)
        rule.setContent { DiffLines(f, d, null, emptyList()) {} }
        rule.onNodeWithTag("diff-cut").assertIsDisplayed()
        rule.onNodeWithText("Git LFS", substring = true).assertIsDisplayed()
        rule.runOnIdle { d = FileDiff(emptyList(), binary = true) }
        shown("diff-binary")
        rule.runOnIdle { d = FileDiff(emptyList(), secret = true) }
        shown("diff-secret")
    }
}
