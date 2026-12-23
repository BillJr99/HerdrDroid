package com.billmongan.herdrdroid.plugins

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** Findings 1+2, round 2: the leftover remove runs for real in a temp HOME. */
class PluginLeftoverShellTest {
    private fun sh(home: java.io.File, command: String, keepHome: Boolean = true): Pair<Int, String> {
        val pb = ProcessBuilder("sh", "-c", command)
        pb.environment().remove("HOME")
        if (keepHome) pb.environment()["HOME"] = home.absolutePath
        pb.redirectErrorStream(true)
        val p = pb.start()
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
        return p.waitFor() to out
    }

    private fun tempHome(): java.io.File = Files.createTempDirectory("leftover").toFile()

    @Test fun plainFolderIsRemoved() {
        val home = tempHome()
        try {
            val leaf = java.io.File(home, ".local/share/herdrdroid/plugins/approvals")
            assertTrue(leaf.mkdirs())
            java.io.File(leaf, "approvals.py").writeText("x")
            val (exit, _) = sh(home, removeLeftoverCommand(trimmedLeaf(".local/share/herdrdroid/plugins/approvals")))
            assertEquals(0, exit)
            assertTrue(!leaf.exists())
        } finally {
            home.deleteRecursively()
        }
    }

    @Test fun linkWithTrailingSlashIsLeftAloneAndItsTargetWhole() {
        val home = tempHome()
        try {
            val target = java.io.File(home, "real/approvals")
            assertTrue(target.mkdirs())
            assertTrue(java.io.File(home, ".local/share/herdrdroid/plugins").mkdirs())
            java.io.File(target, "approvals.py").writeText("x")
            Files.createSymbolicLink(
                java.io.File(home, ".local/share/herdrdroid/plugins/approvals").toPath(),
                target.toPath(),
            )
            // The manifest names the leaf with a trailing slash; the command must not look through it.
            val trimmed = trimmedLeaf(".local/share/herdrdroid/plugins/approvals/")
            assertEquals(".local/share/herdrdroid/plugins/approvals", trimmed)
            val (exit, out) = sh(home, removeLeftoverCommand(trimmed))
            assertEquals(out, 3, exit)
            assertTrue(out, "link, left alone" in out)
            assertTrue(java.io.File(target, "approvals.py").exists())
        } finally {
            home.deleteRecursively()
        }
    }

    @Test fun linkedParentIsLeftAlone() {
        val home = tempHome()
        try {
            val real = java.io.File(home, "realdir/cogload")
            assertTrue(real.mkdirs())
            assertTrue(java.io.File(home, ".local/share/herdrdroid").mkdirs())
            java.io.File(real, "typing.json").writeText("{}")
            Files.createSymbolicLink(
                java.io.File(home, ".local/share/herdrdroid/plugins").toPath(),
                java.io.File(home, "realdir").toPath(),
            )
            val (exit, out) = sh(home, removeLeftoverCommand(trimmedLeaf(".local/share/herdrdroid/plugins/cogload/typing.json")))
            assertEquals(out, 3, exit)
            assertTrue(out, "link, left alone" in out)
            assertTrue(java.io.File(real, "typing.json").exists())
        } finally {
            home.deleteRecursively()
        }
    }

    @Test fun missingPathIsFine() {
        val home = tempHome()
        try {
            val (exit, _) = sh(home, removeLeftoverCommand(trimmedLeaf(".local/share/herdrdroid/plugins/approvals")))
            assertEquals(0, exit)
        } finally {
            home.deleteRecursively()
        }
    }

    @Test fun noHomeDoesNothing() {
        val home = tempHome()
        try {
            val leaf = java.io.File(home, ".local/share/herdrdroid/plugins/approvals")
            assertTrue(leaf.mkdirs())
            val (exit, out) = sh(home, removeLeftoverCommand(trimmedLeaf(".local/share/herdrdroid/plugins/approvals")), keepHome = false)
            assertEquals(out, 4, exit)
            assertTrue(leaf.exists())
        } finally {
            home.deleteRecursively()
        }
    }
}
