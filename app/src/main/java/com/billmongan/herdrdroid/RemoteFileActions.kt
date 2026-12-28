package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.DirEntry
import com.billmongan.herdrdroid.herdr.Herdr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Remote file-browser operations delegated from [AppViewModel]. */
internal object RemoteFileActions {
    suspend fun listDir(herdr: Herdr?, path: String): Result<List<DirEntry>> {
        val h = herdr ?: return Result.failure(IllegalStateException("Not connected."))
        return runCatching { h.listDir(path) }
    }

    /** Runs one file action and reports the outcome to [done] on the main thread. */
    fun run(
        scope: CoroutineScope,
        herdr: () -> Herdr?,
        label: String,
        done: (Result<String>) -> Unit,
        action: suspend (Herdr) -> String,
    ) {
        scope.launch {
            val h = herdr()
            val r = if (h == null) Result.failure(IllegalStateException("Not connected.")) else runCatching { action(h) }
            done(r.recoverCatching { throw IllegalStateException("$label: ${it.message}") })
        }
    }

    fun makeFolder(scope: CoroutineScope, herdr: () -> Herdr?, dir: String, name: String, done: (Result<String>) -> Unit) =
        run(scope, herdr, "Couldn't make the folder", done) { h -> h.makeFolder(dir, name); name }

    fun renameFile(scope: CoroutineScope, herdr: () -> Herdr?, path: String, name: String, done: (Result<String>) -> Unit) =
        run(scope, herdr, "Couldn't rename", done) { h -> h.rename(path, name); name }

    fun recycleFile(scope: CoroutineScope, herdr: () -> Herdr?, path: String, done: (Result<String>) -> Unit) =
        run(scope, herdr, "Couldn't move it to ~/scratch", done) { h -> h.recycle(path) }
}
