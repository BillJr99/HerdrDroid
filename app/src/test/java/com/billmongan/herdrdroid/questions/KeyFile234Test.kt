package com.billmongan.herdrdroid.questions

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.4: the key file of a server's own code tool, read by a real shell. The keys are the RFC's test key and made-up ones. */
class KeyFile234Test {
    private val home: File = Files.createTempDirectory("key-file").toFile()
    private val key = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"

    @After fun clean() { home.deleteRecursively() }

    private fun file(name: String, text: String = key + "\n", mode: String = "rw-------") = File(home, name).also {
        it.parentFile?.mkdirs(); it.writeText(text); Files.setPosixFilePermissions(it.toPath(), PosixFilePermissions.fromString(mode))
    }

    private fun read(path: String): Pair<Int, String> {
        val p = ProcessBuilder("sh", "-c", keyFileCommand(path)).redirectErrorStream(true).apply { environment()["HOME"] = home.path }.start()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }

    @Test fun anOwnClosedFileIsReadByItsWholePathOrFromHome() {
        val f = file("my keys/it's \$HOME;`x` \"q\"")
        assertEquals(0 to key + "\n", read(f.path))
        assertEquals(0 to key + "\n", read("~/my keys/it's \$HOME;`x` \"q\""))
        file("only-read", mode = "r--------"); assertEquals(0, read("~/only-read").first)
        file("*"); File(home, "other").writeText("x")
        assertEquals("nothing is expanded", 0 to key + "\n", read("~/*"))
    }

    @Test fun whatIsNoSuchFileIsNotRead() {
        file("key"); Files.createSymbolicLink(File(home, "link").toPath(), File(home, "key").toPath()); File(home, "folder").mkdir()
        file("group", mode = "rw-r-----"); file("all", mode = "rw----r--"); file("written", mode = "rw--w----"); file("big", "A".repeat(4097)); file("full", "A".repeat(4096))
        for ((name, exit) in listOf("link" to 21, "none" to 22, "folder" to 22, "group" to 24, "all" to 24, "written" to 24, "big" to 25)) {
            val (got, out) = read("~/$name")
            assertEquals(name, exit, got); assertFalse(name, key in out || "AAAA" in out)
            assertFalse(key in keyFileProblem(got, "box"))
        }
        assertEquals(0, read("~/full").first)
        if (File("/etc/passwd").exists() && System.getProperty("user.name") != "root") assertEquals("another user's", 23, read("/etc/passwd").first)
    }

    @Test fun onlyWholePathsAreTaken() {
        for (path in listOf("", "/", "~", "~/", "key", "./key", "~other/key", "\$HOME/key", "/a\nb", "/a\u0000b", "/" + "a".repeat(1000))) {
            assertFalse(path, keyPathAllowed(path))
            assertThrows(IllegalArgumentException::class.java) { keyFileCommand(path) }
        }
    }

    @Test fun aKeyAloneOrAPlainLinkIsTaken() {
        assertEquals(key, keyIn(key)); assertEquals(key, keyIn("  $key\r\n"))
        for (rest in listOf("", "&issuer=Demo", "&algorithm=SHA1&digits=6&period=30")) assertEquals(key, keyIn("otpauth://totp/Demo:me?secret=$key$rest\n"))
    }

    @Test fun everythingElseIsRefused() {
        for (text in listOf("", key.dropLast(1), key + "A", key.lowercase(), key.replace('G', '1'), "$key\n$key", "secret=$key", "{\"key\":\"$key\"}",
            "otpauth://hotp/x?secret=$key&counter=1", "otpauth://totp/x", "otpauth://totp/x?secret=ABC", "otpauth://totp/x?secret=$key&algorithm=SHA256",
            "otpauth://totp/x?secret=$key&digits=8", "otpauth://totp/x?secret=$key&period=60", "otpauth://totp/x?secret=$key&secret=$key",
            "otpauth://totp/x?secret=$key&Digits=6&digits=8", "otpauth://totp/x?secret=$key\nmore", " ".repeat(4097) + key))
            assertNull(text, keyIn(text))
        assertFalse(key in NO_KEY_IN_FILE)
    }

    /** The last six digits of the SHA1 values in RFC 6238, appendix B. */
    @Test fun theCodesAreTheOnesOfTheStandard() {
        for ((seconds, code) in listOf(59L to "287082", 1111111109L to "081804", 1111111111L to "050471", 1234567890L to "005924", 2000000000L to "279037", 20000000000L to "353130")) {
            assertEquals(code, codeAt(key, seconds / 30))
            for (off in listOf(-30, 0, 30)) assertTrue("$off", codeFits(key, code, (seconds + off) * 1000))
            if (seconds > 60) for (off in listOf(-60, 60)) assertFalse("$off", codeFits(key, code, (seconds + off) * 1000))
        }
    }
}
