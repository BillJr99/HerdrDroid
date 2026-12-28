package com.billmongan.herdrdroid

import android.app.Application
import android.app.KeyguardManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.store.KEYS_SILENT
import com.billmongan.herdrdroid.store.KeyWorker
import com.billmongan.herdrdroid.store.PasswordVault
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.store.ServerStore
import com.billmongan.herdrdroid.store.Vaults
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.Security
import java.security.cert.Certificate
import java.time.Duration
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import java.util.concurrent.CountDownLatch
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.launch
import androidx.lifecycle.viewModelScope
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.5: the lock check, the sign-in and the server records with a phone's key store that is late, silent or asks for an unlock. SIMULATION: [FakeKeys] is that store. */
@RunWith(AndroidJUnit4::class)
class KeyStoreLock235Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
    private val answers = CountDownLatch(1)
    private var vm: AppViewModel? = null
    private var far: SlowHerdr? = null

    /** Made-up keys by name, in memory. */
    class FakeKeys : KeyStoreSpi() {
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        override fun engineGetKey(alias: String, password: CharArray?): Key? = keys[alias]
        override fun engineContainsAlias(alias: String) = alias in keys
        override fun engineDeleteEntry(alias: String) { keys.remove(alias) }
        override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)
        override fun engineSize() = keys.size
        override fun engineIsKeyEntry(alias: String) = alias in keys
        override fun engineIsCertificateEntry(alias: String) = false
        override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String): Certificate? = null
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
        override fun engineGetCreationDate(alias: String): Date? = null
        override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<Certificate>?) = Unit
        override fun engineSetKeyEntry(alias: String, key: ByteArray?, chain: Array<Certificate>?) = Unit
        override fun engineSetCertificateEntry(alias: String, cert: Certificate?) = Unit
    }
    private class FakeProvider : Provider("AndroidKeyStore", 1.0, "made up") {
        init { putService(object : Service(this, "KeyStore", "AndroidKeyStore", FakeKeys::class.java.name, null, null) {
            override fun newInstance(constructorParameter: Any?): Any = FakeKeys()
        }) }
    }
    private fun key(n: Int, size: Int = 16) = SecretKeySpec(ByteArray(size) { n.toByte() }, "AES")

    @Before fun store() {
        Security.addProvider(FakeProvider())
        keys.clear()
        keys[Vaults.PW_NEW] = key(1); keys[Vaults.CH_NEW] = key(2)
        Vaults.thereForTest = true
        keyguard.setIsDeviceSecure(true)
        KeyWorker.inline = false
        KeyWorker.limitMs = 300
    }

    @After fun close() {
        answers.countDown()
        vm?.clearForTest()
        idle()
        far?.close()
        Security.removeProvider("AndroidKeyStore")
        keyguard.setIsDeviceSecure(false)
        assertEquals("the main thread asked the key store", emptyList<String>(), KeyWorker.mainCalls.toList())
    }

    private fun silent() { KeyWorker.before = { answers.await() } }
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000L
        while (!done()) { assertTrue("timed out: $what\n${DiagLog.text().lines().takeLast(30).joinToString("\n")}", System.nanoTime() < end); idle(10); Thread.sleep(5) }
    }
    private fun <T> aside(work: () -> T): T {
        var got: Result<T>? = null
        kotlin.concurrent.thread { got = runCatching(work) }.join(10_000)
        return checkNotNull(got) { "still waiting" }.getOrThrow()
    }

    @Test fun nothingKnownIsLockedAndTheAnswerComesByItself() {
        assertNull(Vaults.needsUnlock(app))
        assertTrue(Vaults.locked())
        until("open") { !Vaults.locked() }
        assertEquals(false, Vaults.needsUnlock(app))
        keys[Vaults.PW_NEW] = key(1, 3) // SIMULATION: a key that can't be used now
        Vaults.away()
        assertTrue(aside { Vaults.locked() })
        assertEquals(true, Vaults.needsUnlock(app))
    }

    @Test fun openNeverOutlivesItsWindow() {
        Vaults.justUnlocked()
        silent() // no newer answer can come
        idle(Vaults.WINDOW_SECONDS * 1000L - 1_000)
        assertFalse("the window still runs", Vaults.locked())
        idle(2_000)
        assertTrue("it is over", Vaults.locked())
        assertNull(Vaults.needsUnlock(app))
    }

    @Test fun openFromAnUnlockTheAppDidNotSeeCountsForSeconds() {
        assertFalse(aside { Vaults.locked() })
        silent()
        idle(14_000)
        assertFalse(Vaults.locked())
        idle(2_000)
        assertTrue(Vaults.locked())
    }

    @Test fun openIsVoidOnceTheAppIsBehindOrTheScreenIsOff() {
        silent()
        Vaults.justUnlocked()
        assertFalse(Vaults.locked())
        Vaults.away()
        assertTrue(Vaults.locked())
        Vaults.justUnlocked()
        app.sendBroadcast(android.content.Intent(android.content.Intent.ACTION_SCREEN_OFF)); idle()
        assertTrue("the screen went off", Vaults.locked())
    }

    @Test fun anAnswerThatWasOvertakenIsNotKept() {
        val asked = CountDownLatch(1)
        KeyWorker.limitMs = 5_000
        KeyWorker.before = { asked.countDown(); answers.await() }
        val look = kotlin.concurrent.thread { Vaults.locked() }
        assertTrue(asked.await(5, java.util.concurrent.TimeUnit.SECONDS))
        Vaults.away()
        keys[Vaults.PW_NEW] = key(1, 3)
        answers.countDown()
        look.join(5_000)
        assertEquals("the answer from after it", true, Vaults.needsUnlock(app))
    }

    @Test fun aSilentKeyStoreNeverOpensALockedAppAndThePhonesUnlockDoes() {
        silent()
        val from = System.nanoTime()
        val v = AppViewModel(app).also { vm = it }
        assertTrue(v.locked)
        assertTrue("nothing shows until it is known", v.lockUnknown)
        assertTrue("the start took long", (System.nanoTime() - from) / 1_000_000 < 5_000)
        until("the limit") { !v.lockUnknown }
        assertTrue(v.locked)
        until("said once") { v.notice == KEYS_SILENT }
        v.unlocked()
        assertFalse(v.locked)
        v.onBackground()
        until("behind, it locks again") { v.locked }
    }

    @Test fun anAppThatIsOpenStartsOpenWithoutAsking() {
        val v = AppViewModel(app).also { vm = it }
        until("open") { !v.locked }
        assertFalse(v.lockUnknown)
        KeyWorker.limitMs = 5_000
        silent()
        v.onBackground(); v.onForeground()
        assertTrue("covered until the new answer", v.lockUnknown || v.locked)
        answers.countDown()
        until("the answer") { !v.lockUnknown }
        assertFalse(v.locked)
    }

    @Test fun aLockedAnswerKeepsTheCoverWhileTheNextCheckWaits() {
        val v = AppViewModel(app).also { vm = it }
        until("open") { !v.locked && v.lockAsk?.isActive != true }
        KeyWorker.limitMs = 5_000
        keys[Vaults.PW_NEW] = key(1, 3)
        Vaults.away()
        v.askAppLock()
        val prior = checkNotNull(v.lockAsk)
        v.askAppLock()
        waitForWorkerAnswer(true)
        silent()
        until("the retry started") { prior.isCompleted }
        assertTrue("covered while the retry waits", v.lockUnknown || v.locked)
        answers.countDown()
        until("locked") { v.locked && !v.lockUnknown }
    }

    // Keep the main looper paused until the worker has recorded its answer.
    private fun waitForWorkerAnswer(locked: Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (Vaults.needsUnlock(app) != locked) {
            assertTrue("the worker never answered", System.nanoTime() < end)
            Thread.sleep(5)
        }
    }

    @Test fun anOpenAnswerWaitingForTheMainThreadCannotUncoverAfterScreenOff() {
        val v = AppViewModel(app).also { vm = it }
        until("open") { !v.locked && v.lockAsk?.isActive != true }
        KeyWorker.limitMs = 5_000
        // Work left from the start may look at the keys again right after away(). Its answer is new and good, so go away once more.
        until("covered") { Vaults.away(); v.refreshAppLock(); v.lockUnknown }
        val prior = checkNotNull(v.lockAsk)
        waitForWorkerAnswer(false)
        silent()
        Vaults.away() // The screen-off receiver invalidates the answer without asking again.
        until("the old answer reached the main thread") { prior.isCompleted }
        assertTrue("still covered", v.lockUnknown || v.locked)
        assertNull(Vaults.needsUnlock(app))
        answers.countDown()
        until("a fresh answer opens the app") { !v.lockUnknown && !v.locked }
    }

    @Test fun connectAsksForThePasswordWhenTheSavedOneCannotBeRead() {
        val f = SlowHerdr(10).also { far = it }
        val saved = f.server.copy(passwordCipher = aside { PasswordVault.encrypt("made-up-4711") })
        val v = AppViewModel(app).also { vm = it }
        until("open") { !v.locked }
        silent()
        v.connect(saved, null, remember = false)
        assertTrue(v.connecting)
        until("asked") { v.needPasswordFor != null }
        assertEquals(KEYS_SILENT, v.error)
        v.connect(saved, "made-up-4711", remember = true, openAgent = true)
        until("signed in with the typed one") { v.current != null }
        assertTrue("in the log", "made-up-4711" !in DiagLog.text())
    }

    @Test fun connectReadsTheSavedPasswordItself() {
        val f = SlowHerdr(10).also { far = it }
        val v = AppViewModel(app).also { vm = it }
        until("open") { !v.locked }
        v.connect(f.server.copy(passwordCipher = aside { PasswordVault.encrypt("made-up-4711") }), null, remember = false, openAgent = true)
        until("signed in") { v.current != null }
    }

    private fun texts() = app.getSystemService(android.app.NotificationManager::class.java).activeNotifications.joinToString("\n") {
        listOf("android.text", "android.bigText", "android.title").joinToString(" ") { k -> it.notification.extras.getCharSequence(k)?.toString().orEmpty() } }

    @Test fun behindWithTheWindowOpenAnAlertShowsItsText() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val f = SlowHerdr(10).also { far = it }
        val v = AppViewModel(app).also { vm = it }
        until("open") { !v.locked }
        v.changeWatching(true)
        v.connect(f.server, "made-up-4711", remember = false, openAgent = true)
        until("signed in") { v.current != null && v.panes.any { it.id == "w1:p4" } }
        v.onBackground()
        com.billmongan.herdrdroid.notify.Notify.done(app, "s", "Garden", "w1:p9", "Claude", "The beans are planted.")
        until("the finished agent's words") { "The beans are planted." in texts() }
        f.panes.first { it.id == "w1:p4" }.apply {
            screen = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-single/screen.ansi")).readText(); status = "blocked" }
        Vaults.away()
        val pane = v.panes.first { it.id == "w1:p4" }
        // The first look at a pane only learns it; the second sees that it turned.
        v.noticeChanges(f.server.id, "Garden", listOf(pane)) { v.clientFor(f.server.id) }
        v.noticeChanges(f.server.id, "Garden", listOf(pane.copy(status = com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU))) { v.clientFor(f.server.id) }
        val words = checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(com.billmongan.herdrdroid.herdr.forPhone(f.panes.first { it.id == "w1:p4" }.screen), false, "claude", null)).question.take(20)
        until("the question's words") { words in texts() }
    }

    @Test fun behindWithASilentKeyStoreAnAlertHidesItsText() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        silent()
        com.billmongan.herdrdroid.notify.Notify.done(app, "s", "Garden", "w1:p9", "Claude", "The beans are planted.")
        until("an alert") { com.billmongan.herdrdroid.notify.Notify.LOCKED_TEXT in texts() }
        assertFalse("The beans are planted." in texts())
    }

    @Test fun theKeyScreensGoOnWithoutIt() {
        val v = AppViewModel(app).also { vm = it }
        until("open") { !v.locked }
        silent()
        var line: String? = "not yet"
        v.viewModelScope.launch { line = v.generateKey("made-up") }
        until("given up") { line == null }
        assertEquals(KEYS_SILENT, v.error)
        v.forgetGeneratedKey("made-up")
        var sealed: Result<SealedKey>? = null
        v.viewModelScope.launch { sealed = sealKeyFile("no key", null) }
        until("an answer") { sealed != null }
        assertTrue(sealed!!.isFailure)
    }

    // ---- the server records ----

    private fun server(id: String, pw: String?) = Server(id = id, name = id, host = "h", port = 22, user = "u", herdrPath = "herdr", passwordCipher = pw)
    private fun ServerStore.pw(id: String) = get(id)?.passwordCipher

    @Test fun aPassNeverWritesOverANewerRecordAndAStaleCopyNeverPutsAnOldSealBack() {
        silent() // no save needs the key store
        val s = ServerStore(app)
        listOf("a", "b", "c").forEach { s.save(server(it, "old-$it")) }
        val seen = s.all()
        s.save(server("b", "typed"))
        s.delete("c")
        seen.forEach { s.saveResealed(it, it.copy(passwordCipher = "v2:${it.id}")) }
        assertEquals("v2:a", s.pw("a"))
        assertEquals("the newer one", "typed", s.pw("b"))
        assertNull("a deleted server stays deleted", s.get("c"))
        s.save(server("a", "old-a").copy(fingerprint = "SHA256:new"))
        assertEquals("v2:a", s.pw("a"))
        assertEquals("SHA256:new", s.get("a")!!.fingerprint)
        assertFalse("b is still sealed the old way", s.retireOldKeys(seen))
        s.save(server("a", "typed again"))
        assertEquals("typed again", s.pw("a"))
        assertTrue(s.retireOldKeys(s.all()))
        assertEquals("typed again", s.pw("a"))
    }

    @Test fun aPhoneThatWasDoneBefore235LearnsThatTheOldKeysAreGone() {
        val s = ServerStore(app)
        s.save(server("a", "v2:a"))
        assertEquals(Vaults.MIGRATED, aside { Vaults.migrate(app, s, java.io.File(app.cacheDir, "no-chats-235")) })
        s.save(server("a", "old-a"))
        assertEquals("v2:a", s.pw("a"))
    }

    @Test fun twoWritersLoseNoRecord() {
        val stores = List(2) { ServerStore(app) }
        stores.mapIndexed { n, s -> kotlin.concurrent.thread { repeat(25) { s.save(server("w$n-$it", null)) } } }.forEach { it.join() }
        assertEquals(50, stores[0].all().size)
    }

    @Test fun thePassReSealsEverythingAndASilentStoreEndsItWithTheLockFree() {
        keys.clear()
        keys[Vaults.PW_OLD] = key(3); keys[Vaults.CH_OLD] = key(4)
        val s = ServerStore(app)
        s.save(server("a", aside { PasswordVault.encrypt("made-up-4711") }))
        keys[Vaults.PW_NEW] = key(1); keys[Vaults.CH_NEW] = key(2)
        val chats = java.io.File(app.cacheDir, "no-chats-235")
        var n = 0
        KeyWorker.before = { if (++n > 3) answers.await() }
        val said = aside { Vaults.migrate(app, s, chats) }
        assertTrue(said, said.startsWith("not finished"))
        assertTrue("the old keys stay", Vaults.PW_OLD in keys)
        assertTrue(aside { Vaults.lock.writeLock().run { tryLock().also { if (it) unlock() } } })
        answers.countDown()
        KeyWorker.resetForTest()
        val done = aside { Vaults.migrate(app, s, chats) }
        assertTrue(done, done.startsWith("re-sealed 1 secret"))
        assertFalse(Vaults.PW_OLD in keys)
        assertEquals("made-up-4711", aside { PasswordVault.decrypt(s.pw("a")!!) })
    }

    private companion object { val keys: MutableMap<String, Key> = java.util.concurrent.ConcurrentHashMap() }
}
