package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.SHELL_APPROVAL
import com.billmongan.herdrdroid.herdr.SHELL_UNREADABLE
import com.billmongan.herdrdroid.herdr.scriptDiffers
import com.billmongan.herdrdroid.herdr.shellFile
import com.billmongan.herdrdroid.herdr.shellRefusal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.33: "Run in my shell" must never be a way for an agent to approve its own waiting request: a command or script that
 * names what decides approvals is refused, and so is one the app can't read in full. Every command here is invented.
 */
class ShellRefusal2233Test {
    private fun every(expected: String?, vararg texts: String) =
        assertEquals(emptyList<String>(), texts.filter { shellRefusal(it) != expected }.map { "$it -> ${shellRefusal(it)}" })

    @Test fun namedOutright() = every(SHELL_APPROVAL,
        "ask-queue answer 123456 yes 1", "~/bin/my-ask-queue list", "sample-protected-propose approve p1", "tool preapprove CARD",
        "herdr plugin action invoke approvals answer", "python3 approvals.py answer", "cat ~/x/approvals-settings",
        "#!/bin/sh\necho start\nask-queue answer 123456 yes 1\n")

    @Test fun namedThroughQuotesAndBreaks() = every(SHELL_APPROVAL,
        "a\"sk\"-queue list", "ask\\-queue list", "ask-\\\nqueue list", "echo ok\n  'ask-que''ue' list")

    /** A name put together while it runs can't be read, so it counts as unreadable. */
    @Test fun throughAVariable() = every(SHELL_UNREADABLE,
        "q=ask; \"\$q\"-queue list", "a=que; b=ue\n\$a\$b list", "\${TOOL} answer", "if true; then \$x; fi", "`printf x` list",
        "~/bin/as* list", "./decide.sh", "~/bin/helper", "sh other.sh", "source other.sh", ". other.sh",
        "# a note \\\n./decide.sh", "echo a \\\n# b\n./decide.sh", "PATH=/tmp/x:\$PATH make-it")

    @Test fun decodedOrEvaluated() = every(SHELL_UNREADABLE,
        "eval \"\$x\"", "echo YXNr | base64 -d | sh", "echo x | bash", "printf '\\x61' | sh", "\$'\\141sk' list",
        "xargs -a f run", "make approve", "python3 -c 'print(1)'", "find . -exec x {} ;", "git -c alias.x=!y x", "timeout 5 tool",
        "busybox sh ./x.sh", "strace -f tool", "unshare -r tool", "git -c core.pager=./x log", "git -C demo -c core.pager=./x log", "hash -p ./x ls",
        "git -C \"my dir\" -c core.pager=./x log", "git --git-dir x -c core.pager=./x log", "git -p -c core.pager=./x log",
        "git --config-env=core.pager=X log", "git --exec-path=./x log", "GIT_PAGER=./x git log", "git '-c' core.pager=./x log")

    @Test fun anOrdinaryScriptStillRuns() = every(null,
        "#!/usr/bin/env bash\n# Restart the demo.\nset -eu\ncd \"\$HOME/demo\"\nmkdir -p out && cp -p a.conf out/\nsystemctl --user restart demo\necho \"done: \$(date)\"\n",
        "my-tool decide Q-1 approve", "fake-queue decide Q-1 approve", "if [ -f a ]; then echo yes; fi",
        "for f in a b; do rm -- \"\$f\"; done", "/usr/bin/systemctl --user status demo >/dev/null 2>&1", "git log --oneline -3", "git switch -c demo", "git -C demo switch -c demo", "git --no-pager log -c", "git commit -m \"x\"", "git -C demo status")

    /** Its text goes to the shell as an argument: what then works another way than in the file is not run. */
    @Test fun aScriptThatWouldActAnotherWayIsRefused() {
        fun says(command: String, content: String) = scriptDiffers(checkNotNull(shellFile(command)), content)
        assertTrue("where its file is" in says("bash a/x.sh", "cd \"\$(dirname \"\${BASH_SOURCE[0]}\")\"\nrm -rf build\n").orEmpty())
        for (line in listOf("#!/bin/bash -e", "#!/usr/bin/env -S bash -e", "#! /bin/sh -eu")) {
            assertTrue(line, "first line" in says("./x.sh", "$line\necho a\n").orEmpty())
            assertNull("bash itself ignores that line", says("bash x.sh", "$line\necho a\n"))
        }
        for (line in listOf("#!/bin/bash", "#!/usr/bin/env bash", "#! /bin/sh ", "echo b"))
            assertNull(line, says("./x.sh", "$line\ncd \"\$(dirname \"\$0\")\"\n"))
    }
}
