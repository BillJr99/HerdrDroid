package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.shellFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.2.33: a proposed script is cut into commands only where that is certain. */
class BangSplit2233Test {
    private fun steps(script: String) = BangCommands.plain(script, fenced = true).steps

    @Test fun sixPlainLinesAreSixCommands() {
        val lines = (1..6).map { "my-tool decide Q-$it approve --digest abc$it" }
        assertEquals(lines, steps(lines.joinToString("\n")))
        assertEquals(lines.map { "! $it" }, BangCommands.plain(lines.joinToString("\n")).typed)
    }

    @Test fun blankLinesCommentsAndPromptMarksGo() {
        assertEquals(listOf("make", "make test # all of it", "echo '#1'", "echo \$HOME"),
            steps("# build\n$ make\n\n  # then\n! make test # all of it\n$ echo '#1'\necho \$HOME\n"))
    }

    @Test fun aContinuedLineIsOneCommand() {
        assertEquals(listOf("docker run --rm img echo hi", "ls"), steps("docker run --rm \\\n  img echo hi\nls"))
        assertEquals(listOf("make && make test", "a | b", "ls"), steps("make &&\n  make test\na |\n# why\nb\nls"))
        assertEquals(listOf("false || echo no"), steps("false ||\necho no"))
    }

    @Test fun whatSpansLinesStaysOne() {
        for (one in listOf(
            "cat <<EOF > f\n# not a comment\n$ not a prompt\nEOF",
            "cat <<-'END'\n\tx\n\tEND",
            "for f in a b\ndo\n  echo \$f\ndone",
            "for f in a b; do\n  echo \$f\ndone",
            "while read x; do echo \$x\ndone < f",
            "if true\nthen echo y\nelse echo n\nfi",
            "case \$x in\n  a) echo a ;;\n  *) echo b ;;\nesac",
            "f() {\n  ls\n}",
            "f()\n{\n  ls\n}",
            "( cd /tmp\n  ls )",
            "{ echo a\n  echo b; } > f",
            "echo \"two\nlines\"",
            "x=$(\n  date\n)",
        )) assertEquals(one, listOf(one.trim()), steps(one))
        assertEquals(listOf("for i in 1\ndo ls\ndone", "pwd"), steps("for i in 1\ndo ls\ndone\npwd"))
        assertEquals(listOf("echo done", "echo if", "grep -c '(' f", "ls 2>&1", "pwd"), steps("echo done\necho if\ngrep -c '(' f\nls 2>&1\npwd"))
        // A command that can't be one line is never typed into an input box.
        assertNull(BangCommands.plain("cat <<E\nx\nE\nls").typed)
    }

    @Test fun whatCannotBeCutWithCertaintyStaysWhole() {
        for (script in listOf("echo 'a\nls\npwd", "echo (\nls", "cat <<EOF\nls\npwd", "ls &&", "fi\nls", "if true; then\nls\npwd"))
            assertEquals(script, listOf(script), steps(script))
    }

    @Test fun onlyPlainScriptRunsNameAFile() {
        for (yes in listOf("bash ~/x/y.sh", "sh run", "./go.sh a b=1", "bash /tmp/a.sh --dry-run", "~/bin/x.sh"))
            assertNotNull(yes, shellFile(yes))
        for (no in listOf("bash -c 'ls'", "bash a.sh; ls", "bash a.sh \$X", "make", "/usr/bin/git status", "bash a.sh > f"))
            assertNull(no, shellFile(no))
    }
}
