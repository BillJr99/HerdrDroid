package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

class PullRequest232Test {
    private val head = "a".repeat(40)
    private val ok = """{"name":"build","status":"COMPLETED","conclusion":"SUCCESS"}"""
    private val failed = """{"context":"lint","state":"FAILURE","targetUrl":"https://example.org/log"}"""
    private fun read(checks: String, conflicts: String = "MERGEABLE", comments: String = "") =
        PullRequest.parse("""{"number":7,"title":"Example","state":"OPEN","isDraft":false,
            "url":"https://example.org/team/demo/pull/7","headRefName":"topic","baseRefName":"main",
            "headRefOid":"$head","mergeable":"$conflicts","statusCheckRollup":[$checks],"comments":[$comments]}""")

    @Test fun bothCheckFormatsAndUnknownResults() {
        val pr = read("""$ok,{"name":"test","status":"IN_PROGRESS"},$failed""")
        assertEquals(listOf("lint","test","build"), pr.checks.map { it.name })
        assertEquals("https://example.org/log", pr.checks.first().url)
        assertFalse(pr.green)
        assertTrue(read(ok).green)
        assertFalse(read("").green)
        assertFalse(read(ok,"UNKNOWN").green)
        assertFalse(read(ok,"CONFLICTING").green)
        assertFalse(read("""{"name":"skip","conclusion":"SKIPPED"}""").green)
    }

    @Test fun latestTwenty() {
        val comments = (1..24).joinToString { """{"createdAt":"2026-01-${it.toString().padStart(2,'0')}","body":"text $it"}""" }
        val items = read(ok, comments = comments).comments
        assertEquals(20, items.size)
        assertEquals("text 24", items.first().body)
    }

    @Test fun onlyAllowedMethodAndExactHead() {
        val methods = listOf(MergeMethod.Squash)
        val pr = read(ok)
        assertEquals("gh pr merge 7 --auto --match-head-commit $head --squash --repo 'example.org/team/demo'",
            MergePlan(pr, true, methods).command(MergeMethod.Squash))
        assertFalse(MergePlan(pr, false, methods).command(MergeMethod.Squash).contains("--auto"))
        for (unsafe in listOf(read(""), read(failed), read(ok, "UNKNOWN"), pr.copy(draft = true),
                pr.copy(state = "CLOSED"), pr.copy(head = "abc; exit"))) {
            assertTrue(runCatching { MergePlan(unsafe, false, methods).command(MergeMethod.Squash) }.isFailure)
        }
        assertTrue(runCatching { MergePlan(pr, true, methods).command(MergeMethod.Rebase) }.isFailure)
    }
}
