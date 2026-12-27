package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.GitFolder
import com.billmongan.herdrdroid.herdr.addWorkingCopyCommand
import com.billmongan.herdrdroid.herdr.gitFolderCommand
import com.billmongan.herdrdroid.herdr.parseGitFolder
import com.billmongan.herdrdroid.herdr.shq
import com.billmongan.herdrdroid.herdr.taskCardTitle
import com.billmongan.herdrdroid.herdr.taskMessage
import com.billmongan.herdrdroid.herdr.taskSlug
import com.billmongan.herdrdroid.herdr.workingCopyLeft
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 2.3.2 New task: its text, and its two shell commands against a real git in a temporary folder. */
class NewTaskCommandsTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var repo: File

    private fun run(vararg command: String, cwd: File = temp.root): Triple<Int, String, String> {
        val errors = temp.newFile()
        val process = ProcessBuilder(*command).directory(cwd).redirectError(errors).apply {
            environment()["HOME"] = temp.root.path
            environment()["GIT_CONFIG_NOSYSTEM"] = "1"
        }.start()
        val out = process.inputStream.bufferedReader().readText()
        return Triple(process.waitFor(), out, errors.readText())
    }

    private fun sh(script: String) = run("sh", "-c", script)

    private fun git(vararg args: String): String {
        val (exit, out, err) = run("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", *args, cwd = repo)
        assertEquals(err, 0, exit)
        return out.trim()
    }

    /** A name with a space, a quote and shell syntax, which must all stay text. */
    @Before fun makeRepo() {
        repo = File(temp.root.canonicalFile, "it's a \"repo\" \$(touch pwned)").apply { mkdirs() }
        git("init", "-q")
        git("commit", "-q", "--allow-empty", "-m", "one")
    }

    private fun look(folder: File, slug: String = "fix-login") = parseGitFolder(sh(gitFolderCommand(shq(folder.path), slug)).second)

    private fun repoLook(slug: String = "fix-login") = look(repo, slug) as GitFolder.Repo

    @Test fun theGoalBecomesAPlainName() {
        assertEquals("fix-the-login-page", taskSlug("  Fix the LOGIN page! "))
        assertEquals("rm-rf-home", taskSlug("\$(rm -rf ~); /home"))
        assertEquals("task", taskSlug("../.."))
        assertTrue(taskSlug("a".repeat(39) + " bcd").let { it.length <= 40 && !it.endsWith("-") })
    }

    @Test fun theFirstMessageIsTheGoalDoneWhenAndTheRequestOnly() {
        assertEquals("Fix it\nSay so when it is done.", taskMessage(" Fix it \n", "  "))
        assertEquals("/clear\nDone when: tests pass\nSay so when it is done.", taskMessage("/clear", "tests pass "))
        assertEquals("First line", taskCardTitle("First line\nmore"))
    }

    @Test fun theWorkingCopyIsANewBranchBesideTheRepository() {
        val found = repoLook()
        assertEquals(repo.path, found.top)
        assertEquals(git("rev-parse", "HEAD"), found.head)
        assertEquals("fix-login", found.name)
        val (exit, _, err) = sh(addWorkingCopyCommand(found))
        assertEquals(err, 0, exit)
        val copy = File(found.path)
        assertEquals(repo.parentFile, copy.parentFile)
        assertTrue(File(copy, ".git").isFile)
        assertEquals(found.head, git("rev-parse", "refs/heads/fix-login"))
        assertFalse(File(temp.root, "pwned").exists() || File(repo, "pwned").exists())
        // The name is taken now, as a folder and as a branch.
        assertEquals("fix-login-2", repoLook().name)
    }

    @Test fun uncommittedChangesAreSaidAndTheLookWritesNothing() {
        assertFalse(repoLook().dirty)
        File(repo, "new.txt").writeText("x")
        val index = File(repo, ".git/index")
        val before = index.takeIf { it.exists() }?.lastModified()
        assertTrue(repoLook().dirty)
        assertEquals(before, index.takeIf { it.exists() }?.lastModified())
    }

    @Test fun aFolderInsideTheRepositoryStartsInTheSameFolderOfTheCopy() {
        File(repo, "app/it's").apply { mkdirs() }.resolve("a.txt").writeText("x")
        git("add", ".")
        git("commit", "-q", "-m", "files")
        val found = look(File(repo, "app/it's")) as GitFolder.Repo
        assertEquals("app/it's", found.sub)
        assertEquals(found.path + "/app/it's", found.startIn)
        assertEquals(0, sh(addWorkingCopyCommand(found)).first)
        assertTrue(File(found.startIn, "a.txt").isFile)
    }

    @Test fun aFolderThatIsNotInTheCommitStartsAtTheTopOfTheCopy() {
        val found = look(File(repo, "scratch").apply { mkdirs() }) as GitFolder.Repo
        assertEquals("", found.sub)
        assertEquals(found.path, found.startIn)
    }

    @Test fun aFolderInASubmoduleGetsNoCopy() {
        val library = temp.newFolder("library")
        run("git", "init", "-q", cwd = library)
        run("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "--allow-empty", "-m", "one", cwd = library)
        git("-c", "protocol.file.allow=always", "submodule", "add", "-q", library.path, "lib")
        assertEquals(GitFolder.No("That folder is in a submodule."), look(File(repo, "lib")))
    }

    @Test fun aNameTakenByABranchOrAFolderGetsANumber() {
        git("branch", "fix-login")
        File(temp.root, "fix-login-2").mkdirs()
        assertEquals("fix-login-3", repoLook().name)
    }

    @Test fun anExistingFolderIsNeverUsedEvenWhenEmpty() {
        val found = repoLook()
        val there = File(found.path).apply { mkdirs() }
        val (exit, out, _) = sh(addWorkingCopyCommand(found))
        assertEquals(3, exit)
        assertEquals("", workingCopyLeft(out, found))
        assertTrue(there.list()!!.isEmpty())
        assertEquals("", git("branch", "--list", "fix-login"))
    }

    @Test fun anExistingBranchIsNeverMoved() {
        val found = repoLook()
        git("commit", "-q", "--allow-empty", "-m", "two")
        git("branch", "fix-login")
        val before = git("rev-parse", "fix-login")
        assertEquals(3, sh(addWorkingCopyCommand(found)).first)
        assertEquals(before, git("rev-parse", "fix-login"))
        assertFalse(File(found.path).exists())
    }

    @Test fun aFailureAfterTheCopyWasMadeSaysWhatIsLeft() {
        val hook = File(repo, ".git/hooks/post-checkout")
        hook.parentFile!!.mkdirs()
        hook.writeText("#!/bin/sh\nexit 1\n")
        hook.setExecutable(true)
        val found = repoLook()
        val (exit, out, _) = sh(addWorkingCopyCommand(found))
        assertTrue(exit != 0)
        assertEquals("the folder ${found.path} and the branch fix-login", workingCopyLeft(out, found))
    }

    @Test fun whatIsNotAUsableRepositoryIsSaidInWords() {
        assertEquals(GitFolder.No("That folder is not there."), look(File(temp.root, "nothing")))
        assertEquals(GitFolder.No("That folder is not in a git repository."), look(temp.newFolder("plain")))
        val empty = temp.newFolder("empty")
        run("git", "init", "-q", cwd = empty)
        assertEquals(GitFolder.No("That repository has no commit yet."), look(empty))
    }
}
