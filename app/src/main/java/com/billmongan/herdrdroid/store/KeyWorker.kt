package com.billmongan.herdrdroid.store

import android.os.Handler
import android.os.Looper
import com.billmongan.herdrdroid.BuildConfig
import com.billmongan.herdrdroid.diag.DiagLog
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The phone's key store does not answer. What it sealed is as good as locked: it is kept, never taken for damaged or empty.
 */
class KeyStoreSilent : VaultLocked(IllegalStateException("no answer from the key store"), message = KEYS_SILENT)

/** What the app says once when the key store does not answer. */
internal const val KEYS_SILENT = "This phone's key store doesn't answer. Saved passwords, kept chats and drafts can't be read or saved right now. " +
    "The app goes on without them and keeps trying."

/**
 * 2.3.5: the only way to the phone's key store. On some phones a call to it takes long or never returns, and one made on the
 * main thread stopped the whole app. So:
 *  - every call runs on one thread of its own ([call]), and each running call gets its own time limit;
 *  - the main thread never calls. It hands its work over ([off], [save], [fetch]). A call from it is noted in [mainCalls], and
 *    fails in a debug build and in the tests;
 *  - a limit ends the waiting, not the call. Then every caller gets [KeyStoreSilent] at once. After [AGAIN_MS] one second
 *    thread tries again, never a third: from then on nothing is tried until an old call returns.
 */
object KeyWorker {
    private const val AGAIN_MS = 30_000L
    /** Var for the tests only. */
    @Volatile internal var limitMs = 5_000L
    @Volatile internal var againMs = AGAIN_MS
    /** Tests: runs on the worker before each call, so it can hold one up. */
    @Volatile internal var before: (() -> Unit)? = null
    /** Tests that are not about this: everything runs where it is asked for, at once. */
    @Volatile internal var inline = false
    /** Where the main thread asked the key store itself. Always empty. */
    internal val mainCalls = java.util.Collections.synchronizedList(ArrayList<String>())

    private class Lane(val number: Int) {
        @Volatile var stuck = false
        /** When the call that runs now began, in ms; 0 while none does. */
        @Volatile var began = 0L
        @Volatile var finished = 0L
        val pool = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
            Thread(r, "key-store-$number").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }
    }

    private val inside = ThreadLocal<Boolean>()
    /** The first lane, and the one that replaced it while it hangs. */
    private val lanes = arrayOf(Lane(1), Lane(2))
    private var now = lanes[0]
    private var silentAt = 0L
    private val quiet = MutableStateFlow(false)
    /** True from the first call that was given up until one returns. */
    val silent: StateFlow<Boolean> = quiet

    internal fun onMain(): Boolean = Looper.getMainLooper()?.thread === Thread.currentThread()

    private fun ms() = System.nanoTime() / 1_000_000

    /**
     * Runs [work], which uses the key store. Waits for it, but no call that runs may take longer than the limit: then
     * [KeyStoreSilent]. One that only stands in the queue goes on waiting as long as those before it come back in time.
     */
    fun <T> call(work: () -> T): T {
        if (inline || inside.get() == true) return work()
        if (onMain()) {
            val at = Throwable("the key store was called on the main thread")
            if (mainCalls.size < 20) mainCalls += at.stackTraceToString()
            DiagLog.log("vault", "key store called on the main thread: " + at.stackTrace.drop(1).joinToString(" < ", limit = 6) { "${it.fileName}:${it.lineNumber}" })
            if (BuildConfig.DEBUG) throw AssertionError(at.message, at)
        }
        val lane = open() ?: throw KeyStoreSilent()
        val task = FutureTask(Callable {
            inside.set(true)
            lane.began = ms()
            try { before?.invoke(); work() } finally { inside.remove(); lane.finished = ms(); lane.began = 0L; returned(lane) }
        })
        lane.pool.execute(task)
        val asked = ms()
        while (true) {
            // Between calls, count silence from the last answer even if the queue is older.
            val began = lane.began
            val finished = lane.finished
            val since = if (began == 0L) maxOf(asked, finished) else began
            try {
                return task.get((limitMs - (ms() - since)).coerceAtLeast(1), TimeUnit.MILLISECONDS)
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            } catch (e: TimeoutException) {
                // Another one runs by now, or this one: its own time counts.
                if (!lane.stuck && (lane.began != began || lane.finished != finished)) continue
                // One that still waits behind another never starts now. One that runs goes on; nobody gets what it returns.
                task.cancel(false)
                givenUp(lane)
                throw KeyStoreSilent()
            }
        }
    }

    /** The lane to use now; null while the key store is silent. */
    @Synchronized private fun open(): Lane? {
        if (!now.stuck) return now
        val other = lanes.first { it !== now }
        if (other.stuck || System.nanoTime() / 1_000_000 - silentAt < againMs) return null
        now = other
        return other
    }

    @Synchronized private fun givenUp(lane: Lane) {
        if (!lane.stuck) {
            lane.stuck = true
            silentAt = System.nanoTime() / 1_000_000
            DiagLog.log("vault", "the key store has not answered for $limitMs ms; the app goes on without it")
        }
        quiet.value = true
    }

    @Synchronized private fun returned(lane: Lane) {
        if (!lane.stuck) { if (lane === now && quiet.value) { quiet.value = false }; return }
        lane.stuck = false
        // The lane that answers is the one to use: the other may still hang.
        now = lane
        quiet.value = false
        DiagLog.log("vault", "the key store answers again")
    }

    // ---- For callers on the main thread --------------------------------------------------------------

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Saves and reads of sealed texts, one at a time in the order they were asked for. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val line: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    /** Runs [work] off the main thread and returns what it gives. */
    internal suspend fun <T> off(work: () -> T): T = if (inline) work() else withContext(Dispatchers.IO) { work() }

    /** Runs [work] in the line. It outlives the screen that asked for it: the last draft is saved while the app closes. */
    internal fun <T> save(work: () -> T): Deferred<T> =
        if (inline) CompletableDeferred<T>().apply { runCatching(work).fold(::complete, ::completeExceptionally) } else scope.async(line) { work() }

    /** Runs [read] in the line, then hands its result to [then] on the main thread. */
    internal fun <T> fetch(read: () -> T, then: (Result<T>) -> Unit) {
        if (inline) return then(runCatching(read))
        scope.launch(line) {
            val got = runCatching(read)
            Handler(Looper.getMainLooper()).post { then(got) }
        }
    }

    /** For the tests: as at a fresh start. Calls still held up belong to the test that held them. */
    @Synchronized internal fun resetForTest() {
        lanes[0] = Lane(1); lanes[1] = Lane(2); now = lanes[0]
        silentAt = 0L; quiet.value = false; before = null; limitMs = 5_000L; againMs = AGAIN_MS; mainCalls.clear()
    }
}
