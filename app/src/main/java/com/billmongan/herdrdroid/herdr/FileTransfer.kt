package com.billmongan.herdrdroid.herdr

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A closed channel is never a commit. Only the final zero frame and digest can publish a file. */
internal object FileTransfer {
    const val CHUNK = 64 * 1024
    private const val MISMATCH = "The file size or checksum changed. Try again."
    private const val FULL = "There isn't enough free space on the computer."
    private const val EXISTS = "A file with that name is already there."

    // The server holds one chunk. link publishes atomically without replacing a concurrent upload.
    private val script = """
import sys, os, stat, tempfile, shutil, hashlib, struct, errno, signal
def disconnected(*args):
    raise SystemExit(1)
signal.signal(signal.SIGHUP, disconnected)
signal.signal(signal.SIGTERM, disconnected)
mode, path, size = sys.argv[1:]
size = int(size)
src, dst = sys.stdin.buffer, sys.stdout.buffer
def status(text):
    print(text, flush=True)
def receive(folder):
    if os.path.lexists(path):
        return status('exists')
    if shutil.disk_usage(folder).free < max(1, size):
        return status('full')
    with tempfile.NamedTemporaryFile(dir=folder) as f:
        status('ready')
        while True:
            raw = src.read(4)
            if len(raw) != 4:
                return
            n, = struct.unpack('>I', raw)
            if not n:
                break
            if n > 65536:
                return
            data = src.read(n)
            if len(data) != n:
                return
            f.write(data)
        f.flush()
        os.fsync(f.fileno())
        length = os.fstat(f.fileno()).st_size
        trailer = src.read(40)
        if len(trailer) != 40:
            return
        digest = hashlib.sha256()
        f.seek(0)
        for block in iter(lambda: f.read(65536), b''):
            digest.update(block)
        if (size >= 0 and length != size) or trailer != struct.pack('>Q', length) + digest.digest():
            return status('changed')
        if mode == 'put':
            mask = os.umask(0)
            os.umask(mask)
            os.fchmod(f.fileno(), 0o666 & ~mask)
        os.link(f.name, path)
    status('ok')
    status(path)
def send():
    fd = os.open(path, os.O_RDONLY | os.O_NONBLOCK)
    with os.fdopen(fd, 'rb') as f:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode):
            return status('invalid')
        left = info.st_size
        status(left)
        if src.read(1) != b'Y':
            return
        digest = hashlib.sha256()
        while left:
            data = f.read(min(left, 65536))
            if not data:
                return
            dst.write(data)
            digest.update(data)
            left -= len(data)
        dst.write(digest.digest())
        dst.flush()
try:
    if mode == 'get':
        send()
    else:
        folder = os.path.dirname(path) or '.'
        if mode == 'attach':
            os.makedirs(folder, mode=0o700, exist_ok=True)
        receive(folder)
except OSError as e:
    status('full' if e.errno in (errno.ENOSPC, errno.EDQUOT) else 'exists' if e.errno == errno.EEXIST else 'failed')
""".trimIndent()

    fun command(python: String, mode: String, path: String, size: Long): String {
        val file = programPath(path)
        return "$python -I -c ${shq(script)} $mode $file $size"
    }

    private fun DataInputStream.status(): String {
        val line = java.io.ByteArrayOutputStream()
        while (line.size() < 8192) {
            val b = read()
            if (b < 0) error("The file transfer stopped. Try again.")
            if (b == 10) return when (val s = line.toString("UTF-8")) {
                "full" -> error(FULL)
                "exists" -> error(EXISTS)
                "invalid" -> error("That isn't a regular file.")
                "changed" -> error(MISMATCH)
                "failed" -> error("The computer couldn't read or write the file.")
                else -> s
            }
            line.write(b)
        }
        error("Invalid file transfer response.")
    }

    suspend fun upload(source: InputStream, size: Long, input: InputStream, output: OutputStream,
                       progress: suspend (Long, Long) -> Unit): UploadReceipt {
        val reply = DataInputStream(input)
        check(reply.status() == "ready") { "The computer couldn't start the upload." }
        val wire = DataOutputStream(output)
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(CHUNK)
        var count = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = source.read(buffer)
            if (n < 0) break
            if (n == 0) continue
            count += n
            check(size < 0 || count <= size) { MISMATCH }
            progress(count, size)
            hash.update(buffer, 0, n)
            wire.writeInt(n)
            wire.write(buffer, 0, n)
        }
        check(size < 0 || count == size) { MISMATCH }
        currentCoroutineContext().ensureActive()
        val digest = hash.digest()
        wire.writeInt(0)
        wire.writeLong(count)
        wire.write(digest)
        wire.flush()
        check(reply.status() == "ok") { MISMATCH }
        return UploadReceipt(reply.status(), count, digest.joinToString("") { "%02x".format(it) })
    }

    suspend fun download(input: InputStream, output: OutputStream, open: () -> OutputStream,
                         progress: suspend (Long, Long) -> Unit) {
        val wire = DataInputStream(input)
        val size = wire.status().toLongOrNull()?.takeIf { it >= 0 } ?: error("Couldn't read the file size.")
        progress(0, size)
        output.write('Y'.code)
        output.flush()
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(CHUNK)
        var count = 0L
        fun nextBlock(): Int {
            val n = minOf(size - count, CHUNK.toLong()).toInt()
            wire.readFully(buffer, 0, n)
            hash.update(buffer, 0, n)
            count += n
            if (count == size) check(hash.digest().contentEquals(ByteArray(32).also { wire.readFully(it) })) { MISMATCH }
            return n
        }
        // The picker may have confirmed replacement of an existing document. Wait for data before truncating it.
        var n = nextBlock()
        currentCoroutineContext().ensureActive()
        open().use { target ->
            while (true) {
                currentCoroutineContext().ensureActive()
                target.write(buffer, 0, n)
                progress(count, size)
                if (count == size) break
                n = nextBlock()
            }
        }
    }
}

/** Before opening for write, only a confirmed empty picker result can be removed. */
internal class PickedDocument(private val write: () -> OutputStream, private val size: () -> Long?,
                              private val delete: () -> Boolean) {
    private var opened = false
    fun open() = write().also { opened = true }

    fun failed() {
        if (!opened && runCatching { size() }.getOrNull() != 0L) return
        val removed = runCatching { delete() }.getOrDefault(false)
        if (opened && !removed) runCatching { write().close() }
    }
}
