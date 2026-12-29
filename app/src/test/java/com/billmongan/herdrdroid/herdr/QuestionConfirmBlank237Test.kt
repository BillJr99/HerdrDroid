package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * races-ba3f7bbfcf: a blank read during alert confirmation was fed to decide as a null read,
 * which forgot the run. Alternating good and blank reads restarted the count while the budget ran
 * out, so the alert card was lost. A blank read is now skipped without touching the run.
 */
class QuestionConfirmBlank237Test {
    private val full = "Earlier reply line.\n\n────────────────────\n Allow this command?\n\n   ls -la\n\n ❯ 1. Yes\n   2. No\n\n Esc to cancel · Tab to amend"

    @Test fun aBlankReadBetweenGoodOnesStillConfirms() = runBlocking {
        val prompt = checkNotNull(detectPrompt(full, true, "gemini"))
        val reads = ArrayDeque(listOf("", full))
        val confirmed = confirmByReads(full, prompt, "gemini", null, maxReads = 3) { reads.removeFirstOrNull() }
        assertNotNull("the blank read reset the confirmation run", confirmed)
    }
}
