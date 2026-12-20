package com.billmongan.herdrdroid.diag

import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardEdit
import com.billmongan.herdrdroid.board.BoardEditKind
import com.billmongan.herdrdroid.board.BoardServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.20 (hd2220-bench-filing): a shared bench report from either app becomes a Board card draft.
 * The parser reads only known fields from failed rows, the draft carries no raw text or telemetry,
 * and dedupe is exact per source and case across cached cards and queued creates.
 */
class BenchFilingTest {
    private val herdrdroidReport = benchReport(
        "2.2.20", true,
        mapOf("B01" to BenchMark.Passed, "B02" to BenchMark.Failed, "B03" to BenchMark.Unavailable),
        mapOf("B01" to 5L, "B02" to 3L),
        mapOf("B02" to "answer not delivered"),
        9L,
    )

    private val lodestoneReport = """
        LODESTONE BENCH REPORT fw=v1.2.3 build=tx pass=1 fail=1 skip=0 unrun=16
        B01 PASS time=5s evidence=ok
        B02 FAIL time=3s evidence=answer not delivered
        LODESTONE PENDING REPORT fw=v1.2.3 build=tx pass=0 fail=1 skip=0 unrun=7
        B19 FAIL evidence=pending failed
        LODESTONE RECOVERY REPORT fw=v1.2.3 build=tx pass=0 fail=1 skip=0 unrun=10 unknown=0
        telemetry board=rev1 jedec=ABC flash_bytes=4194304 staging_fits=1 activation=disabled calibration=ok uid=secret-uid
        R03 FAIL time=2s evidence=staging interrupted
        LODESTONE SAFE DIAGNOSTICS app=app9 ran=10 pass=9 fail=1 unavailable=0 unrun=0 elapsed=7s
        measurements battery=80
        A01 PASS
        A02 FAIL evidence=shape mismatch
    """.trimIndent()

    @Test fun parsesHerdrdroidFailedRowsOnly() {
        val failures = parseBenchFailures(herdrdroidReport)
        assertEquals(listOf("B02"), failures.map { it.id })
        val b02 = failures.single()
        assertEquals("HerdrDroid", b02.source)
        assertEquals("HerdrDroid", b02.section)
        assertEquals("chat", b02.screen)
        assertEquals(3L, b02.timeSeconds)
        assertEquals("answer not delivered", b02.evidence)
        assertEquals("2.2.20", b02.version)
        assertEquals("local-safe", b02.build)
    }

    @Test fun parsesAllFourLodestoneSectionsFailedRowsOnly() {
        val failures = parseBenchFailures(lodestoneReport)
        assertEquals(listOf("B02", "B19", "R03", "A02"), failures.map { it.id })
        assertEquals(listOf("bench", "pending", "recovery", "safe"), failures.map { it.section })
        assertEquals("v1.2.3", failures.single { it.id == "R03" }.version)
        assertEquals("tx", failures.single { it.id == "R03" }.build)
        assertEquals("app9", failures.single { it.id == "A02" }.version)
        // Telemetry and measurements never enter a parsed row.
        assertTrue(failures.none { it.evidence.contains("uid=") || it.evidence.contains("battery=") })
        assertTrue(failures.none { it.id == "A01" })
    }

    @Test fun malformedAndUntrustedInputYieldsNothingOrKnownFieldsOnly() {
        assertTrue(parseBenchFailures("").isEmpty())
        assertTrue(parseBenchFailures("hello world\nnot a report").isEmpty())
        val hostile = """
            HERDRDROID BENCH REPORT version=2.2.20 build=local-safe pass=0 fail=1 unavailable=0 unrun=11 elapsed=1s
            B02 FAIL screen=chat time=1s evidence=ok
            Z99 FAIL screen=chat time=1s evidence=unknown id
            B02 FAIL screen=chat time=notanumber evidence=bad time
            B03 FAIL screen=chat time=2s evidence=${"x".repeat(500)}
        """.trimIndent()
        val failures = parseBenchFailures(hostile)
        assertEquals(listOf("B02", "B03"), failures.map { it.id })
        assertTrue("evidence is bounded", failures.single { it.id == "B03" }.evidence.length <= 121)
    }

    @Test fun draftCarriesOnlyKnownSafeFields() {
        val failure = parseBenchFailures(herdrdroidReport).single()
        val fields = benchCardDraft(failure)
        assertEquals("HerdrDroid bench B02 failed on 2.2.20", fields.optString("title"))
        assertEquals("backlog", fields.optString("state"))
        val notes = fields.optString("resume_notes")
        assertTrue(notes, notes.contains("bench herdrdroid b02"))
        assertTrue(notes, notes.contains("FAIL"))
        assertTrue(notes, notes.contains("answer not delivered"))
        assertFalse(fields.toString().contains("telemetry"))
        assertFalse(fields.toString().contains("uid="))
    }

    @Test fun lodestoneDraftUsesTheLodestoneSourceAndId() {
        val failure = parseBenchFailures(lodestoneReport).single { it.id == "R03" }
        val fields = benchCardDraft(failure)
        assertTrue(fields.optString("title").contains("Lodestone bench R03"))
        assertTrue(fields.optString("resume_notes").contains("bench lodestone r03"))
    }

    @Test fun dedupeMatchesCardsAndQueuedCreatesExactlyPerSourceAndCase() {
        val card = BoardCard(JSONObject().put("id", "c1").put("title", "HerdrDroid bench B02 failed on 2.2.20").put("status", "backlog"))
        val queued = BoardEdit(
            token = "t1", kind = BoardEditKind.Create, id = null, rev = null,
            fields = JSONObject().put("title", "Lodestone bench R03 failed on v1.2.3"),
        )
        val state = mapOf("srv" to BoardServer("store", cards = mapOf(card.id to card), edits = listOf(queued)))
        val match = findBenchCard(state, "srv", "HerdrDroid", "B02")
        assertTrue(match is BenchMatch.Card)
        assertEquals("c1", (match as BenchMatch.Card).card.id)
        val queuedMatch = findBenchCard(state, "srv", "Lodestone", "R03")
        assertTrue(queuedMatch is BenchMatch.Queued)
        // A different source with the same case id is a different card.
        assertNull(findBenchCard(state, "srv", "Lodestone", "B02"))
        assertNull(findBenchCard(state, "other", "HerdrDroid", "B02"))
        assertNull(findBenchCard(state, "srv", "HerdrDroid", "B01"))
    }

    @Test fun dedupeFindsACardByResumeNotesWhenTheTitleChanged() {
        val draft = benchCardDraft(parseBenchFailures(herdrdroidReport).single())
        val card = BoardCard(
            JSONObject().put("id", "c1").put("title", "Renamed by the user")
                .put("resume_notes", draft.optString("resume_notes")).put("status", "backlog"),
        )
        val state = mapOf("srv" to BoardServer("store", cards = mapOf(card.id to card)))
        val match = findBenchCard(state, "srv", "HerdrDroid", "B02")
        assertTrue(match is BenchMatch.Card)
        assertEquals("c1", (match as BenchMatch.Card).card.id)
    }

    @Test fun aFailedRowWithNoScreenStillDrafts() {
        val failure = parseBenchFailures(lodestoneReport).single { it.id == "B19" }
        val fields = benchCardDraft(failure)
        assertNotNull(fields.optString("title"))
        assertTrue(fields.optString("resume_notes").contains("bench lodestone b19"))
    }

    @Test fun roundtripsAnActualHerdrdroidReportWithAFailedTerminalViewRow() {
        val report = benchReport(
            "2.2.20", true, mapOf("B03" to BenchMark.Failed), mapOf("B03" to 7L), mapOf("B03" to "no device"), 42L,
        )
        val failures = parseBenchFailures(report)
        assertEquals(listOf("B03"), failures.map { it.id })
        val b03 = failures.single()
        assertEquals("terminal view", b03.screen)
        assertEquals(7L, b03.timeSeconds)
        assertEquals("no device", b03.evidence)
        assertEquals("2.2.20", b03.version)
        assertEquals("local-safe", b03.build)
    }

    @Test fun parsesRealLodestoneShareSectionsWithCounts() {
        val failures = parseBenchFailures(lodestoneReport)
        assertEquals(listOf("B02", "B19", "R03", "A02"), failures.map { it.id })
        assertEquals(listOf("bench", "pending", "recovery", "safe"), failures.map { it.section })
        assertEquals("v1.2.3", failures.single { it.id == "B19" }.version)
        assertEquals("tx", failures.single { it.id == "B19" }.build)
        assertEquals("app9", failures.single { it.id == "A02" }.version)
    }

    @Test fun rejectsUnsafeHeaderValues() {
        val hostile = "HERDRDROID BENCH REPORT version=/Users/someone/private build=local-safe pass=0 fail=1 unavailable=0 unrun=11 elapsed=1s\n" +
            "B02 FAIL screen=chat time=1s evidence=ok"
        assertTrue(parseBenchFailures(hostile).isEmpty())
    }

    @Test fun rejectsUnknownIdsForBothApps() {
        val herd = "HERDRDROID BENCH REPORT version=2.2.20 build=local-safe pass=0 fail=2 unavailable=0 unrun=10 elapsed=1s\n" +
            "B99 FAIL screen=chat time=1s evidence=ok\n" +
            "B01 FAIL screen=chat time=1s evidence=ok"
        assertEquals(listOf("B01"), parseBenchFailures(herd).map { it.id })

        val lode = "LODESTONE BENCH REPORT fw=v1 build=tx pass=0 fail=2 skip=0 unrun=16\n" +
            "B99 FAIL time=1s evidence=ok\n" +
            "B18 FAIL time=1s evidence=ok"
        assertEquals(listOf("B18"), parseBenchFailures(lode).map { it.id })
    }

    @Test fun skipsOverflowingExplicitTimeButKeepsAbsentLodestoneTime() {
        val herd = "HERDRDROID BENCH REPORT version=2.2.20 build=local-safe pass=0 fail=1 unavailable=0 unrun=11 elapsed=1s\n" +
            "B01 FAIL screen=chat time=99999999999999999999999s evidence=ok"
        assertTrue(parseBenchFailures(herd).isEmpty())

        val lode = "LODESTONE BENCH REPORT fw=v1 build=tx pass=0 fail=2 skip=0 unrun=16\n" +
            "B01 FAIL time=99999999999999999999999s evidence=overflow\n" +
            "B02 FAIL evidence=absent time is valid"
        val failures = parseBenchFailures(lode)
        assertEquals(listOf("B02"), failures.map { it.id })
        assertEquals(0L, failures.single().timeSeconds)
    }

    @Test fun acceptsTheRealLodestoneIdRangesPerSection() {
        val report = listOf(
            "LODESTONE BENCH REPORT fw=v1 build=tx pass=0 fail=1 skip=0 unrun=17",
            "B18 FAIL",
            "LODESTONE PENDING REPORT fw=v1 build=tx pass=0 fail=1 skip=0 unrun=6",
            "B25 FAIL",
            "LODESTONE RECOVERY REPORT fw=v1 build=tx pass=0 fail=1 skip=0 unrun=10 unknown=0",
            "R11 FAIL",
            "LODESTONE SAFE DIAGNOSTICS app=app9 ran=1 pass=0 fail=1 unavailable=0 unrun=9 elapsed=1s",
            "A10 FAIL",
        ).joinToString("\n")
        assertEquals(listOf("B18", "B25", "R11", "A10"), parseBenchFailures(report).map { it.id })
    }

    @Test fun theDraftScreenComesFromTheKnownCheckNotTheReport() {
        val hostile = "HERDRDROID BENCH REPORT version=2.2.20 build=local-safe pass=0 fail=1 unavailable=0 unrun=11 elapsed=1s\n" +
            "B02 FAIL screen=/Users/someone/private time=1s evidence=ok"
        val failure = parseBenchFailures(hostile).single()
        val notes = benchCardDraft(failure).optString("resume_notes")
        assertTrue(notes.contains("screen=Chat"))
        assertFalse(notes.contains("/Users/someone/private"))
    }

    @Test fun repeatedSourceSectionIdIsDeduped() {
        val report = "LODESTONE BENCH REPORT fw=v1 build=tx pass=0 fail=2 skip=0 unrun=16\n" +
            "B02 FAIL time=1s evidence=first\n" +
            "B02 FAIL time=2s evidence=second"
        val failures = parseBenchFailures(report)
        assertEquals(listOf("B02"), failures.map { it.id })
        assertEquals("first", failures.single().evidence)
    }

    @Test fun markerBoundaryDoesNotMatchB010ForB01() {
        val card = BoardCard(
            JSONObject().put("id", "c1")
                .put("title", "HerdrDroid bench B010 failed on 2.2.20")
                .put("status", "backlog"),
        )
        val state = mapOf("srv" to BoardServer("store", cards = mapOf(card.id to card)))
        assertNull(findBenchCard(state, "srv", "HerdrDroid", "B01"))
        assertTrue(findBenchCard(state, "srv", "HerdrDroid", "B010") is BenchMatch.Card)
    }
}
