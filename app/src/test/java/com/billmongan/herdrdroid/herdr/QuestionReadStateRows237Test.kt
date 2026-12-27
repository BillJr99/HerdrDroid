package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * speed-f4b3903ab1: onRead now strips the scrollback once and shares the rows between the
 * whole-dialog check and the comparison rows. This pins that the row helpers agree with the
 * public forms, so the single-pass path cannot drift from the old two-pass behavior.
 */
class QuestionReadStateRows237Test {
    private fun stripped(s: String) = stripAnsi(s).replace("\r", "").lines().filter { it.isNotBlank() }

    @Test fun theSharedRowsMatchThePublicReaders() {
        val screen = "out\u001B[31m red \u001B[0m\n\n────\n ❯ 1. Yes\n   2. No\n\n Esc to cancel · Tab to amend\n\n"
        assertEquals(QuestionReadState.questionRows(screen), QuestionReadState.questionRowsOf(stripped(screen)))
        assertEquals(QuestionReadState.wholeDialog(screen, "claude"), QuestionReadState.wholeDialogRows(stripped(screen), "claude"))
    }
}
