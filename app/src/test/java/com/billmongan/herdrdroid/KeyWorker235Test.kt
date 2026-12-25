package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import android.os.Looper
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.ChangeComments
import com.billmongan.herdrdroid.herdr.LineComment
import com.billmongan.herdrdroid.store.KEYS_SILENT
import com.billmongan.herdrdroid.store.KeyStoreSilent
import com.billmongan.herdrdroid.store.KeyWorker
import com.billmongan.herdrdroid.transcript.ChatStore
import com.billmongan.herdrdroid.transcript.QPart
import com.billmongan.herdrdroid.transcript.QuestionItem
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.5: the phone's key store never answers, or answers late. SIMULATION: every made-up seal goes through [KeyWorker], as the real ones do. */
@RunWith(AndroidJUnit4::class)
class KeyWorker235Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val dir = File(app.cacheDir, "chats-235").apply { deleteRecursively() }
    private val drafts = app.getSharedPreferences("composer-drafts", Context.MODE_PRIVATE)
    private val answers = CountDownLatch(1)
    private var vm: AppViewModel? = null
    private var far: SlowHerdr? = null

    @Before fun worker() {
        KeyWorker.inline = false
        KeyWorker.limitMs = 300
        val turn = { b: ByteArray -> KeyWorker.call { b.reversedArray() } }
        DraftSeal.seal = turn
        DraftSeal.open = turn
    }

    @After fun close() {
        answers.countDown()
        vm?.clearForTest()
        idle()
        far?.close()
        assertEquals("the main thread asked the key store", emptyList<String>(), KeyWorker.mainCalls.toList())
    }

    private fun silent() { KeyWorker.before = { answers.await() } }
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun until(what: String, advanceMs: Long = 10, done: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000L
        while (!done()) { assertTrue("timed out: $what\n${DiagLog.text().lines().takeLast(30).joinToString("\n")}", System.nanoTime() < end); idle(advanceMs); Thread.sleep(5) }
    }
    private fun <T> aside(work: () -> T): Result<T> {
        var got: Result<T>? = null
        kotlin.concurrent.thread { got = runCatching(work) }.join(10_000)
        return checkNotNull(got) { "still waiting" }
    }
    private fun sealed(text: String) = Base64.encodeToString(text.toByteArray().reversedArray(), Base64.NO_WRAP)
    private fun keptDraft(text: String) = sealed(JSONObject().put("at", System.currentTimeMillis()).put("drafts", JSONObject().put("|w1:p1", text)).toString())
    private fun threads() = Thread.getAllStackTraces().keys.count { it.name.startsWith("key-store-") && it.isAlive }

    @Test fun oneHungCallIsReplacedOnceAndNoThreadsPileUp() {
        KeyWorker.againMs = 0
        val before = threads()
        val started = AtomicInteger()
        KeyWorker.before = { started.incrementAndGet(); answers.await() }
        assertTrue(aside { KeyWorker.call { 1 } }.exceptionOrNull() is KeyStoreSilent)
        assertTrue(aside { KeyWorker.call { 2 } }.exceptionOrNull() is KeyStoreSilent)
        val from = System.nanoTime()
        repeat(50) { assertTrue(aside { KeyWorker.call { 3 } }.exceptionOrNull() is KeyStoreSilent) }
        assertTrue("later ones wait for nothing", (System.nanoTime() - from) / 1_000_000 < 50 * 300 / 2)
        assertEquals("the call and its one replacement", 2, started.get())
        assertTrue("threads", threads() - before <= 2)
        assertTrue(KeyWorker.silent.value)
        answers.countDown()
        until("an old call returned") { !KeyWorker.silent.value }
        assertEquals(4, aside { KeyWorker.call { 4 } }.getOrThrow())
    }

    @Test fun withinTheFirstHalfMinuteNothingIsTriedAgain() {
        val started = AtomicInteger()
        KeyWorker.before = { started.incrementAndGet(); answers.await() }
        repeat(5) { assertTrue(aside { KeyWorker.call { 1 } }.exceptionOrNull() is KeyStoreSilent) }
        assertEquals(1, started.get())
    }

    @Test fun aLongQueueOfHealthyCallsIsNoSilence() {
        KeyWorker.before = { Thread.sleep(150) }
        val got = java.util.concurrent.ConcurrentLinkedQueue<Result<Int>>()
        List(60) { n -> kotlin.concurrent.thread { got += runCatching { KeyWorker.call { n } } } }.forEach { it.join(30_000) }
        assertEquals("all have an answer", (0 until 60).toList(), got.map { it.getOrThrow() }.sorted())
        assertFalse(KeyWorker.silent.value)
    }

    @Test fun theMainThreadMayNotAsk() {
        assertThrows(AssertionError::class.java) { KeyWorker.call { 1 } }
        assertEquals(1, KeyWorker.mainCalls.size)
        KeyWorker.mainCalls.clear()
    }

    @Test fun whatWasTypedIsNeverWrittenOverByAStartThatCouldNotReadIt() {
        val kept = keptDraft("the beans")
        drafts.edit().putString("sealed", kept).commit()
        silent()
        val v = AppViewModel(app).also { vm = it }
        v.setComposerDraft("w1:p1", "and the peas")
        idle(5_000); Thread.sleep(500); idle(5_000)
        assertEquals("the file", kept, drafts.getString("sealed", null))
        assertEquals("and the peas", v.composerDrafts["|w1:p1"])
        until("said once") { KeyWorker.silent.value && v.notice.orEmpty() == KEYS_SILENT }
        answers.countDown()
        until("both are there", advanceMs = 0) { v.composerDrafts["|w1:p1"] == "the beans\nand the peas" }
        until("and are kept") {
            drafts.getString("sealed", null).let { it != kept && it != null &&
                "the beans\\nand the peas" in String(Base64.decode(it, Base64.NO_WRAP).reversedArray()) }
        }
    }

    @Test fun commentsWaitForTheKeptOnes() {
        val file = HashMap<String, String?>()
        val one = LineComment("changed||notes.txt", "notes.txt", 1, false, "a", "first")
        val two = LineComment("changed||notes.txt", "notes.txt", 2, false, "b", "second")
        fun book() = ChangeComments({ p -> KeyWorker.call { file[p] } }, aside = true) { p, t -> KeyWorker.call { file[p] = t } }
        book().put("p", one)
        until("written") { file["p"] != null }
        val kept = file["p"]
        silent()
        val late = book()
        assertEquals(emptyList<LineComment>(), late.of("p"))
        late.put("p", two)
        assertEquals(listOf("second"), late.of("p").map { it.text })
        Thread.sleep(500); idle()
        assertEquals("nothing is written before the kept ones are read", kept, file["p"])
        answers.countDown()
        until("both") { late.of("p").map { it.text } == listOf("first", "second") }
    }

    @Test fun commentsThatCouldNotBeReadAreNeverWrittenOver() {
        val prefs = app.getSharedPreferences("change-comments", Context.MODE_PRIVATE)
        val one = LineComment("changed||notes.txt", "notes.txt", 1, false, "a", "first")
        openChangeComments(app).put("p", one)
        until("written") { prefs.contains("p") }
        val kept = prefs.getString("p", null)
        val open = DraftSeal.open
        DraftSeal.open = { throw java.security.ProviderException("a passing failure") }
        val late = openChangeComments(app)
        late.put("p", one.copy(line = 2, text = "second"))
        Thread.sleep(300); idle()
        assertEquals("unread, so not written", kept, prefs.getString("p", null))
        DraftSeal.open = open
        until("both") { late.of("p").map { it.text } == listOf("first", "second") }
        // Damaged for good: set aside, and the place is free again.
        prefs.edit().putString("q", sealed("no list")).commit()
        val next = openChangeComments(app)
        next.put("q", one)
        until("set aside") { prefs.getString("damaged|q", null) == sealed("no list") && prefs.contains("q") }
    }

    @Test fun theWordsOfASearchComeLaterAndNeverOverTypedOnes() {
        val prefs = app.getSharedPreferences("chat-search", Context.MODE_PRIVATE)
        prefs.edit().putString("q", sealed("tomatoes")).commit()
        silent()
        val s = ChatSearchState(app)
        assertEquals("", s.query)
        s.query = "beans"
        answers.countDown()
        until("saved") { prefs.getString("q", null) == sealed("beans") }
        assertEquals("beans", s.query)
    }

    @Test fun theChatsAndTheirFilesStayWhenEverySealWaits() {
        val turn = { b: ByteArray -> KeyWorker.call { b.reversedArray() } }
        val f = SlowHerdr(10).also { far = it }
        ChatStore(dir, { b: ByteArray -> b.reversedArray() }, { b: ByteArray -> b.reversedArray() })
            .saveQuestions(f.server.id, "w1:p4", listOf(QuestionItem("q1", listOf(QPart(question = "Shall I plant the beans?")))))
        val v = AppViewModel(app).apply { chatStoreForTest = ChatStore(dir, turn, turn) }.also { vm = it }
        v.connect(f.server, "made-up-4711", remember = false, openAgent = true)
        until("the first pane") { v.screen is Screen.Agent }
        silent()
        val from = System.nanoTime()
        listOf("w1:p4", "w1:p6", "w1:p5", "w1:p4").forEach { v.openPane(it); idle() }
        val ms = (System.nanoTime() - from) / 1_000_000
        assertTrue("four chats took $ms ms", ms < 8_000)
        assertNull("not read, so not empty either", v.loadedQuestions(f.server.id, "w1:p4"))
        until("said in plain words") { KeyWorker.silent.value && v.notice.orEmpty() == KEYS_SILENT }
        answers.countDown()
        // Drain posted work without advancing to the next scheduled key-store probe.
        until("the kept question", advanceMs = 0) { v.questionsFor("w1:p4").any { it.key == "q1" } }
    }

    @Test fun aDeleteThatCannotReadTheKeptPairsWritesNothing() {
        val file = hashMapOf("ids" to "[\"a\"]", "s/a" to "{}")
        val was = file.toMap()
        val store = AskTwoStore({ p -> KeyWorker.call { file[p] } }, { p, t -> if (t == null) file -= p else file[p] = t })
        silent()
        assertTrue(aside { store.put(store.get()) }.isFailure)
        assertEquals(was, file)
    }

    @Test fun aKeptPairIsNotTakenForDamaged() {
        val prefs = app.getSharedPreferences("shapes-235", Context.MODE_PRIVATE)
        val (read, write) = sealedPrefs(app, "shapes-235")
        for (t in listOf("[1]", "{\"a\":1}")) {
            aside { write("p", t) }.getOrThrow()
            assertEquals(t, aside { read("p") }.getOrThrow())
        }
        prefs.edit().putString("p", sealed("broken")).commit()
        assertNull(aside { read("p") }.getOrThrow())
        assertEquals(sealed("broken"), prefs.getString("damaged|p", null))
    }

    /** Every other way to the key store would bypass the worker. */
    @Test fun onlyOneFileKnowsTheKeyStoreAndItAsksThroughTheWorker() {
        val main = File("src/main/java/com/billmongan/herdrdroid").takeIf { it.isDirectory } ?: File("app/src/main/java/com/billmongan/herdrdroid")
        val named = main.walk().filter { it.extension == "kt" }.filter { f ->
            f.readLines().any { l -> Regex("""KeyStore\.getInstance|"AndroidKeyStore"|java\.security\.KeyStore\b""").containsMatchIn(l.substringBefore("//")) }
        }.map { it.name }.toList()
        assertEquals(listOf("ServerStore.kt"), named)
    }
}
