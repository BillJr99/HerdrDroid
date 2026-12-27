package com.billmongan.herdrdroid

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.PickedDocument
import com.billmongan.herdrdroid.herdr.FileTransfer
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.LongText
import com.billmongan.herdrdroid.herdr.UploadReceipt
import com.billmongan.herdrdroid.herdr.safeName
import kotlinx.coroutines.*

internal const val MOBILE_LIMIT = 100L * 1024 * 1024

/** One foreground transfer, bound to the computer that was open when it began. */
internal class FileTransfers(private val vm: AppViewModel) {
    private val app get() = vm.getApplication<Application>()
    private var job: Job? = null
    var name by mutableStateOf("")
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var consent by mutableStateOf<CompletableDeferred<Unit>?>(null)
        private set
    private var allowed = false
    private var last = -1L

    fun cancel() { job?.cancel() }

    private suspend fun progress(count: Long, size: Long) {
        val limit = maxOf(count, size)
        if (count != size && last >= 0 && count - last < 1024 * 1024 &&
            !(last <= MOBILE_LIMIT && count > MOBILE_LIMIT)) return
        last = count
        if (!allowed && limit > MOBILE_LIMIT) {
            val network = app.getSystemService(ConnectivityManager::class.java)
            if (network?.getNetworkCapabilities(network.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) {
                val ask = CompletableDeferred<Unit>()
                consent = ask
                ask.await()
                consent = null
                allowed = true
            }
        }
        status = LongText.size(count) + if (size >= 0) " of " + LongText.size(size) else ""
    }

    private fun <T> start(label: String, done: (Result<T>) -> Unit,
                          action: suspend (Herdr, Any) -> T) {
        if (job != null) return done(Result.failure(IllegalStateException("Another file is being transferred.")))
        val h = vm.herdr
        val connection = h?.connectionIdentity
        if (vm.locked || h == null || connection == null) return done(Result.failure(IllegalStateException("Not connected.")))
        name = label
        last = -1
        allowed = false
        status = "Getting ready…"
        job = vm.viewModelScope.launch(start = CoroutineStart.LAZY) {
            val result = runCatching {
                val value = withContext(Dispatchers.IO) { action(h, connection) }
                check(!vm.locked && vm.herdr === h && h.connectionIdentity === connection) { "The connection changed." }
                value
            }
            status = null
            consent = null
            job = null
            done(if (isActive) result else Result.failure(CancellationException("Transfer cancelled.")))
        }
        job?.start()
    }

    fun upload(uri: Uri, dir: String?, done: (Result<UploadReceipt>) -> Unit) {
        start("attachment", done) { h, connection ->
            require(uri.scheme == "content") { "It isn't a file that another app shared." }
            val resolver = app.contentResolver
            val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            val size = resolver.query(uri, columns, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                c.getColumnIndex(columns[0]).takeIf { it >= 0 }?.let { name = c.getString(it) ?: name }
                c.getColumnIndex(columns[1]).takeIf { it >= 0 && !c.isNull(it) }?.let { c.getLong(it) }
            } ?: -1L
            val path = if (dir == null) {
                val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "file" }
                "~/.herdrdroid/inbox/${java.util.UUID.randomUUID()}-$safe"
            } else dir.trimEnd('/') + "/" + (safeName(name) ?: error("That name can't be used for a file."))
            require('\n' !in path && '\r' !in path) { "That name can't be used for a file." }
            progress(0, size)
            val command = FileTransfer.command(h.PY, if (dir == null) "attach" else "put", path, size)
            val source = resolver.openInputStream(uri) ?: error("Couldn't open the file on the phone.")
            source.use {
                h.ssh.beginSend()
                try {
                    h.ssh.transfer(command, connection) { input, output ->
                        FileTransfer.upload(source, size, input, output, ::progress)
                    }
                } finally { h.ssh.endSend() }
            }
        }
    }

    /** The Save as result belongs only to this visit. Never read the same path on another computer. */
    fun destination(path: String): (Uri) -> Unit {
        val visit = vm.answerVisit
        val server = vm.herdr
        return save@{ uri ->
            if (visit != vm.answerVisit || vm.herdr !== server || vm.locked || uri.scheme != "content") return@save
            start<Unit>(path.substringAfterLast('/'), { result ->
                result.onSuccess { vm.notice = "Saved $name." }.onFailure {
                    if (it !is CancellationException) vm.error = "Couldn't save $name. ${it.message}"
                }
            }) { h, connection ->
                val resolver = app.contentResolver
                val command = FileTransfer.command(h.PY, "get", path, -1)
                val document = PickedDocument(
                    write = { resolver.openOutputStream(uri, "wt") ?: error("Couldn't open the document.") },
                    size = {
                        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                            val index = c.getColumnIndex(OpenableColumns.SIZE)
                            if (index >= 0 && c.moveToFirst() && !c.isNull(index)) c.getLong(index) else null
                        }
                    },
                    delete = { DocumentsContract.deleteDocument(resolver, uri) },
                )
                try {
                    h.ssh.transfer(command, connection) { input, output ->
                        document.open().use { FileTransfer.download(input, output, it, ::progress) }
                    }
                } catch (e: Exception) {
                    document.failed()
                    throw e
                }
            }
        }
    }
}

@Composable
internal fun TransferDialog(files: FileTransfers) {
    val progress = files.status ?: return
    val ask = files.consent
    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (ask == null) files.name else "Use mobile data?") },
        text = { Text(if (ask == null) progress else "${files.name} is over 100 MB.") },
        confirmButton = {
            if (ask != null) TextButton(onClick = { ask.complete(Unit) }) { Text("Continue") }
        },
        dismissButton = { TextButton(onClick = files::cancel) { Text("Cancel") } },
    )
}
