package com.billmongan.herdrdroid.plugins

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.4: the commands for missing software, run by a real shell with made-up package managers. No real one is on its path. */
class NeedsInstall234Test {
    private val bin: File = Files.createTempDirectory("needs").toFile()
    private val log get() = File(bin, "log").let { if (it.exists()) it.readLines() else emptyList() }
    /** What ran with sudo, apart from the question whether it would. */
    private val asSudo get() = log.filter { it.startsWith("sudo ") && it != "sudo -n true" }

    @After fun clean() { bin.deleteRecursively() }

    private fun program(name: String, body: String) = File(bin, name).run { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }

    /**
     * [flags]: "nolist" has no package list before an update, "stale" can't fetch before one, "fails" never installs.
     * [sudo]: whether it works without a password; null: there is none.
     */
    private fun server(vararg managers: String, uid: Int = 1000, sudo: Boolean? = true, version: String = "3.12.3", system: String = "Linux", flags: List<String> = emptyList()) {
        bin.listFiles()?.forEach { it.delete() }
        for (tool in listOf("sh", "sed", "tail", "env", "true")) {
            val real = listOf("/bin", "/usr/bin").map { File(it, tool) }.first { it.exists() }
            Files.createSymbolicLink(File(bin, tool).toPath(), real.toPath())
        }
        program("id", "echo $uid"); program("uname", "echo $system")
        if (sudo != null) program("sudo", "echo \"sudo \$*\" >> \"\$D/log\"\n" + if (sudo) "shift; exec \"\$@\"" else "exit 1")
        flags.forEach { File(bin, it).createNewFile() }
        for (m in managers) program(m, """
            echo "$m ${'$'}*" >> "${'$'}D/log"
            case " ${'$'}* " in
              *" update "*) : > "${'$'}D/fresh" ;;
              *" info "*|*" -Si "*) echo "Name    : python3"; echo "Version : $version-1" ;;
              *" search "*) echo "python3-$version-r1" ;;
              *) [ ! -e "${'$'}D/fails" ] || { echo "E: broken packages"; exit 100; }
                 if [ -e "${'$'}D/stale" ] && [ ! -e "${'$'}D/fresh" ]; then echo "E: Unable to fetch some archives"; exit 100; fi
                 echo "Setting up"; : > "${'$'}D/installed" ;;
            esac
        """.trimIndent())
        program("apt-cache", """
            [ -e "${'$'}D/nolist" ] && [ ! -e "${'$'}D/fresh" ] && exit 0
            echo "${'$'}2:"
            echo "  Installed: (none)"
            echo "  Candidate: 1:$version-0ubuntu2"
        """.trimIndent())
    }

    private fun sh(command: String): Pair<Int, String> {
        val own = command.replace(":/usr/local/sbin:/usr/sbin:/sbin:/usr/bin:/bin", "")
        assertFalse("only the made-up programs", own == command)
        val p = ProcessBuilder("/bin/sh", "-c", own).redirectErrorStream(true)
            .apply { environment().clear(); environment()["PATH"] = bin.path; environment()["D"] = bin.path }.start()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }

    private fun look(vararg needs: PluginNeed, old: Boolean = false) =
        needsStep(sh(needsLookCommand(PluginNeed.PYTHON_312 in needs)).second, needs.toList(), "box", old)

    private val expected = mapOf(
        PackageManager.APT to "env DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=l apt-get -y -o DPkg::Lock::Timeout=120 --no-remove --no-upgrade --no-install-recommends install python3 procps git",
        PackageManager.DNF to "dnf -y install python3 procps-ng git",
        PackageManager.YUM to "yum -y install python3 procps-ng git",
        PackageManager.PACMAN to "pacman -S --noconfirm --needed python procps-ng git",
        PackageManager.ZYPPER to "zypper --non-interactive install --no-recommends python3 procps git",
        PackageManager.APK to "apk --no-cache add python3 procps git",
    )
    private val all = listOf(PluginNeed.PYTHON, PluginNeed.PYTHON_312, PluginNeed.PYTHON_USR, PluginNeed.PS, PluginNeed.GIT)

    @Test fun eachPackageManagerIsFoundAndRunsWhatTheQuestionShows() {
        for (m in PackageManager.entries) for (root in listOf(true, false)) {
            server(m.program, uid = if (root) 0 else 1000)
            val plan = (look(*all.toTypedArray()) as NeedsStep.Ask).plan
            assertEquals(NeedsPlan(m, all, sudo = !root), plan)
            assertEquals((if (root) "" else "sudo -n ") + expected.getValue(m), plan.command)
            File(bin, "log").delete()
            val (exit, out) = sh(needsInstallCommand(plan))
            assertEquals("$m $out", 0, exit)
            assertTrue(File(bin, "installed").exists())
            assertTrue("$m: $log", expected.getValue(m).substringAfter("NEEDRESTART_MODE=l ") in log)
            assertEquals("$m: $log", if (root) emptyList<String>() else listOf(plan.command), asSudo)
            assertFalse("no list is fetched that is there: $log", log.any { " update" in it })
        }
    }

    @Test fun aptFetchesItsListOnlyWhenItIsMissingOrOld() {
        server("apt-get", flags = listOf("nolist"))
        val plan = (look(PluginNeed.PYTHON, PluginNeed.PYTHON_312) as NeedsStep.Ask).plan
        assertEquals("sudo -n apt-get -o DPkg::Lock::Timeout=120 update", plan.update)
        assertEquals(0, sh(needsInstallCommand(plan)).first)
        assertEquals(listOf(plan.update, plan.command), asSudo)
        server("apt-get", flags = listOf("stale"))
        assertEquals(0, sh(needsInstallCommand(plan)).first)
        assertEquals(listOf(plan.command, plan.update, plan.command), asSudo)
    }

    /** What is left of a lost connection or an ended wait: nobody reads any more, and the shell gets a hangup. */
    @Test fun theInstallGoesOnAndIsReadToTheEndWithNobodyListening() {
        server("dnf", uid = 0)
        program("dnf", """
            : > "${'$'}D/started"
            while [ ! -e "${'$'}D/go" ]; do :; done
            i=0; while [ ${'$'}i -lt 20000 ]; do echo "Setting up part ${'$'}i"; i=${'$'}((i+1)); done
            : > "${'$'}D/installed"
        """.trimIndent())
        val command = needsInstallCommand(NeedsPlan(PackageManager.DNF, listOf(PluginNeed.PS), sudo = false)).replace(":/usr/local/sbin:/usr/sbin:/sbin:/usr/bin:/bin", "")
        val p = ProcessBuilder("/bin/sh", "-c", "echo \$\$ > \"\$D/pid\"; exec $command")
            .apply { environment().clear(); environment()["PATH"] = bin.path; environment()["D"] = bin.path }.start()
        fun until(file: String) { repeat(1000) { if (!File(bin, file).exists()) Thread.sleep(10) }; assertTrue(file, File(bin, file).exists()) }
        until("started")
        p.inputStream.close(); p.errorStream.close(); p.outputStream.close()
        assertEquals(0, ProcessBuilder("/bin/sh", "-c", "kill -HUP ${File(bin, "pid").readText().trim()}").start().waitFor())
        File(bin, "go").createNewFile()
        until("installed")
        p.waitFor()
    }

    @Test fun aFailureSaysWhyAndIsNotTriedAgain() {
        server("apt-get", flags = listOf("fails"))
        val plan = NeedsPlan(PackageManager.APT, listOf(PluginNeed.PYTHON), sudo = true)
        val (exit, out) = sh(needsInstallCommand(plan))
        assertEquals(100, exit); assertTrue(out, "broken packages" in out)
        assertEquals(listOf(plan.command), asSudo)
    }

    @Test fun sudoThatNeedsAPasswordIsLeftToYou() {
        server("dnf", sudo = false)
        val step = look(PluginNeed.PYTHON_USR, PluginNeed.PS) as NeedsStep.ByHand
        assertEquals("sudo dnf install python3 procps-ng", step.command); assertTrue(step.why, "asks for a password" in step.why)
        assertEquals("also when it asks only later", 77, sh(needsInstallCommand(NeedsPlan(PackageManager.DNF, listOf(PluginNeed.PS), sudo = true))).first)
        assertFalse(File(bin, "installed").exists())
        assertEquals("sudo is only asked whether it would", setOf("sudo -n true"), log.toSet())
    }

    @Test fun withoutSudoTheCommandIsForRoot() {
        server("apk", sudo = null)
        val step = look(PluginNeed.GIT) as NeedsStep.ByHand
        assertEquals("apk add git", step.command); assertTrue(step.why, "as root" in step.why)
    }

    @Test fun anUnknownPackageManagerAndMacGetWordsOnly() {
        server()
        val unknown = look(PluginNeed.PYTHON_USR, PluginNeed.PS) as NeedsStep.ByHand
        assertNull(unknown.command); assertTrue(unknown.why, "python3 and procps" in unknown.why)
        server("apt-get", system = "Darwin")
        assertEquals("xcode-select --install", (look(PluginNeed.PYTHON_USR) as NeedsStep.ByHand).command)
        assertEquals("brew install python", (look(PluginNeed.PYTHON, PluginNeed.PYTHON_312) as NeedsStep.ByHand).command)
    }

    @Test fun anOlderPythonIsNeitherInstalledForTheBoardNorReplaced() {
        for (m in PackageManager.entries) {
            server(m.program, version = "3.9.18")
            val step = look(PluginNeed.PYTHON, PluginNeed.PYTHON_312) as NeedsStep.ByHand
            assertTrue(step.why, "Python 3.9." in step.why); assertNull(step.command)
            assertEquals("$m", 78, sh(needsInstallCommand(NeedsPlan(m, listOf(PluginNeed.PYTHON, PluginNeed.PYTHON_312), sudo = true))).first)
            assertFalse(File(bin, "installed").exists())
            assertTrue("other plugins take it", look(PluginNeed.PYTHON) is NeedsStep.Ask)
            assertTrue("never replaces" in (look(PluginNeed.PYTHON_312, old = true) as NeedsStep.ByHand).why)
        }
    }

    @Test fun onlyTheTablesNamesGetIntoACommand() {
        for (m in PackageManager.entries) {
            for (need in listOf(PluginNeed.HERMES, PluginNeed.QUEUE)) {
                assertThrows(IllegalArgumentException::class.java) { m.packageFor(need) }
                assertThrows(IllegalArgumentException::class.java) { NeedsPlan(m, listOf(PluginNeed.PYTHON, need), sudo = true) }
            }
            for (need in all) assertTrue(m.packageFor(need) in setOf("python3", "python", "procps", "procps-ng", "git"))
        }
        // What the server says chooses a row of the table and nothing else.
        val step = needsStep("has-sudo\nsudo\nmanager-evil; reboot\nmanager-apt-get\npython 3 12; reboot\nlook-end", listOf(PluginNeed.PYTHON), "box; reboot", false) as NeedsStep.Ask
        assertEquals(NeedsPlan(PackageManager.APT, listOf(PluginNeed.PYTHON), true), step.plan)
        assertFalse("reboot" in needsInstallCommand(step.plan))
        assertNull("an answer that is not whole", needsStep("root\nmanager-apt-get", listOf(PluginNeed.PYTHON), "box", false))
    }
}
