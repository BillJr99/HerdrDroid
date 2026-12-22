package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19 (the user: "When you give a ! command I'd like a button to instantly execute it ... an execute option in the
 * long press menu"): which commands in an agent's message the long-press menu offers to Execute.
 */
class BangExecutable2219Test {
    private fun sends(text: String) = BangCommands.executable(text).map { it.sendText }

    @Test fun aBareBangLineIsOffered() {
        assertEquals(listOf("! ls -la"), sends("Run this:\n\n! ls -la\n\nthen tell me."))
    }

    @Test fun aBangInsideACodeBlockIsOffered() {
        assertEquals(listOf("! git status"), sends("Try:\n\n```\n! git status\n```"))
    }

    @Test fun severalAreOfferedEachOnceInOrder() {
        assertEquals(listOf("! pwd", "! ls", "! git log --oneline -3"),
            sends("! pwd\n\n```sh\n! ls\n```\n\nand `! git log --oneline -3`\n\n! pwd"))
    }

    @Test fun noBangMeansNothingToExecute() {
        assertTrue(sends("Nothing to run here. Use ls to list files.").isEmpty())
    }

    @Test fun anExclamationInProseIsNotACommand() {
        assertTrue(sends("Great news! The build passed! Now ! is a shell-mode key.").isEmpty())
        assertTrue(sends("This is exciting !\nAnd so is this! ls").isEmpty())
    }

    @Test fun placeholdersAndMultiLineBlocksAreNotOffered() {
        assertTrue(sends("! <command>\n\n```\n! your-command-here\n```").isEmpty())
        assertTrue(sends("```\n! git status\n! git log\n```").isEmpty())
    }

    @Test fun theSendTextIsTheExactLineAsWritten() {
        assertEquals(listOf("! echo \"a  b\" | wc -c"), sends("! echo \"a  b\" | wc -c"))
    }
}
