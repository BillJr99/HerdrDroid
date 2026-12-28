package com.billmongan.herdrdroid.herdr

import java.io.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private fun receiver(file: File, size: Long, mode: String = "put"): Process =
    ProcessBuilder("sh", "-c", "umask 027; " + FileTransfer.command("python3", mode, file.path, size)).start()

/** Separate VM so an accidental readBytes fails even when Gradle has gigabytes available. */
object SmallHeapTransfer {
    @JvmStatic fun main(args: Array<String>) = runBlocking {
        val file = File(args.single())
        val size = 200L * 1024 * 1024
        val source = object : InputStream() {
            var position = 0L
            override fun read(): Int = error("Expected block reads")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (position == size) return -1
                check(len <= FileTransfer.CHUNK)
                val n = minOf(len.toLong(), size - position).toInt()
                repeat(n) { b[off + it] = (position++ * 31 + position / 65537).toByte() }
                return n
            }
        }
        val up = receiver(file, size)
        val receipt = FileTransfer.upload(source, size, up.inputStream, up.outputStream) { _, _ -> }
        check(up.waitFor() == 0 && receipt.size == size && file.length() == size && receipt.path == file.path)
        val down = receiver(file, -1, "get")
        val sink = object : OutputStream() {
            var count = 0L
            override fun write(b: Int) = error("Expected block writes")
            override fun write(b: ByteArray, off: Int, len: Int) {
                repeat(len) { check(b[off + it] == (count++ * 31 + count / 65537).toByte()) }
            }
        }
        FileTransfer.download(down.inputStream, down.outputStream, { sink }) { _, _ -> }
        check(down.waitFor() == 0 && sink.count == size)
    }
}

class FileTransfer238Test {
    @get:Rule val folder = TemporaryFolder()
    private val target get() = File(folder.root, "a file's name")

    @Test fun failedBeforeOpeningProtectsExistingAndUnknownDocumentsButRemovesEmptyOnes() {
        for (known in listOf(true, false)) {
            target.writeText("existing")
            val doc = PickedDocument({ target.outputStream() }, { if (known) target.length() else null }, { target.delete() })
            doc.failed()
            assertTrue("Existing document deleted before opening", target.exists())
            assertEquals("existing", target.readText())
        }
        target.writeText("")
        PickedDocument({ error("Do not open") }, { target.length() }, { target.delete() }).failed()
        assertFalse(target.exists())
    }

    @Test fun failedGetAndLostFirstBlockDoNotOpenOrTruncateAnExistingDocument() = runBlocking {
        target.writeText("existing")
        for (response in listOf("failed\n", "123\n", "0\n", "4\nxy")) {
            var opened = false
            val doc = PickedDocument({ opened = true; target.outputStream() }, { target.length() }, { false })
            val r = runCatching {
                FileTransfer.download(response.byteInputStream(), ByteArrayOutputStream(), doc::open) { _, _ -> }
            }
            assertTrue(r.isFailure)
            doc.failed()
            assertFalse(opened)
            assertEquals("existing", target.readText())
        }
        var truncated = false
        PickedDocument({ truncated = true; target.outputStream() }, { 0L }, { false }).failed()
        assertFalse(truncated)
    }

    @Test fun partialDocumentIsCleanedUpOnlyAfterWritingBegan() = runBlocking {
        val doc = PickedDocument({ target.outputStream() }, { target.length() }, { target.delete() })
        val input = ("${FileTransfer.CHUNK + 1}\n".toByteArray() + ByteArray(FileTransfer.CHUNK)).inputStream()
        val r = runCatching {
            FileTransfer.download(input, ByteArrayOutputStream(), doc::open) { _, _ -> }
        }
        assertTrue(r.exceptionOrNull() is EOFException)
        assertEquals(FileTransfer.CHUNK.toLong(), target.length())
        doc.failed()
        assertFalse(target.exists())
    }

    @Test fun growingLogDownloadsOnlyTheAnnouncedBytes() = runBlocking {
        target.writeText("first")
        val p = receiver(target, -1, "get")
        val bytes = ByteArrayOutputStream()
        FileTransfer.download(p.inputStream, p.outputStream, { bytes }) { count, _ ->
            if (count == 0L) target.appendText("later")
        }
        assertEquals("first", bytes.toString("UTF-8"))
        assertEquals("firstlater", target.readText())
    }

    @Test fun projectUploadRespectsUmaskAndAttachmentStaysPrivate() = runBlocking {
        for ((mode, permissions) in listOf("put" to "rw-r-----", "attach" to "rw-------")) {
            val file = File(folder.root, mode)
            val p = receiver(file, 2, mode)
            FileTransfer.upload("ok".byteInputStream(), 2, p.inputStream, p.outputStream) { _, _ -> }
            val bits = java.nio.file.Files.getPosixFilePermissions(file.toPath())
            assertEquals(permissions, java.nio.file.attribute.PosixFilePermissions.toString(bits))
        }
    }

    @Test fun twoHundredMiBRoundTripWith24MiBHeap() {
        val cp = listOf(SmallHeapTransfer::class.java, FileTransfer::class.java, Unit::class.java, Job::class.java)
            .map { File(it.protectionDomain.codeSource.location.toURI()).path }.distinct().joinToString(File.pathSeparator)
        val child = ProcessBuilder("${System.getProperty("java.home")}/bin/java", "-Xmx24m", "-cp", cp,
            SmallHeapTransfer::class.java.name, target.path).redirectErrorStream(true).start()
        try {
            assertTrue(child.waitFor(90, TimeUnit.SECONDS))
            assertEquals(child.inputStream.bufferedReader().readText(), 0, child.exitValue())
        } finally { child.destroyForcibly() }
    }

    private fun cleaned(p: Process) {
        p.outputStream.close()
        assertTrue(p.waitFor(5, TimeUnit.SECONDS))
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test fun cancelAndLinkLossLeaveNoPartialFile() = runBlocking {
        for (cancel in listOf(false, true)) {
            val size = 2L * FileTransfer.CHUNK
            val p = receiver(target, size)
            val failure = runCatching {
                FileTransfer.upload(ByteArray(size.toInt()).inputStream(), size, p.inputStream, p.outputStream) { n, _ ->
                    if (n == size) {
                        p.outputStream.flush()
                        if (cancel) throw CancellationException("Cancel") else throw IOException("Connection lost")
                    }
                }
            }.exceptionOrNull()
            assertTrue(if (cancel) failure is CancellationException else failure is IOException)
            cleaned(p)
        }
        val retry = receiver(target, -1)
        val saved = FileTransfer.upload("retry".byteInputStream(), -1, retry.inputStream, retry.outputStream) { _, _ -> }
        assertEquals(5L, saved.size)
        assertEquals("retry", target.readText())
    }

    @Test fun wrongDigestNeverPublishesAndTruncatedDownloadFails() = runBlocking {
        val p = receiver(target, 1)
        val response = p.inputStream.bufferedReader()
        assertEquals("ready", response.readLine())
        DataOutputStream(p.outputStream).apply {
            writeInt(1); writeByte(42); writeInt(0); writeLong(1); write(ByteArray(32)); flush()
        }
        assertEquals("changed", response.readLine())
        cleaned(p)
        for (bad in listOf("2\nx".toByteArray(), "1\nx".toByteArray() + ByteArray(32))) {
            assertTrue(runCatching {
                FileTransfer.download(bad.inputStream(), ByteArrayOutputStream(), { ByteArrayOutputStream() }) { _, _ -> }
            }.isFailure)
        }
    }

    @Test fun fullServerRefusesBeforeReadingAndExistingFileSurvives() = runBlocking {
        val p = receiver(target, Long.MAX_VALUE)
        val failure = runCatching {
            FileTransfer.upload(object : InputStream() { override fun read(): Int = error("read before ready") },
                Long.MAX_VALUE, p.inputStream, p.outputStream) { _, _ -> }
        }.exceptionOrNull()
        assertEquals("There isn't enough free space on the computer.", failure?.message)
        cleaned(p)
        target.writeText("keep")
        val other = receiver(target, 2)
        assertEquals("exists", other.inputStream.bufferedReader().readLine())
        assertEquals("keep", target.readText())
    }
}
