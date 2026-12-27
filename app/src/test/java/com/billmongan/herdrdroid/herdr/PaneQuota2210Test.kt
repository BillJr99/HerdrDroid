package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.store.Server
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaneQuota2210Test {
    private val now = Instant.parse("2026-01-01T00:10:00Z")
    private val timestamp = "2026-01-01T00:05:00Z"
    private val valid = """{"p1":{"used_percent":12.5,"observed_at":"$timestamp"}}"""
    private val pane = Pane("p1", "t1", "w1", "demo", Status.IDLE, "", "", terminalId = "term1")

    @Test fun acceptsOnlyNumericPercentAndUsableTimestamp() {
        assertEquals(mapOf("p1" to PaneQuotaReading(12.5, Instant.parse(timestamp))), parsePaneQuotas(valid, now))
        listOf(
            "garbage", "[]", valid + "{}", valid.replace("12.5", "\"12.5\""),
            valid.replace("12.5", "true"), valid.replace("12.5", "1e400"), valid.replace("12.5", "-1"),
            valid.replace("12.5", "101"), valid.replace(timestamp, "yesterday"),
            valid.replace(timestamp, "2026-01-01T02:00:00Z"), valid.replace("\"$timestamp\"", "123"),
        ).forEach { assertTrue(it, parsePaneQuotas(it, now).isEmpty()) }
    }

    @Test fun paneCommandOnlyAddsRecognizedWindowNames() {
        fun window(label: String) = parsePaneQuotas(valid.replace("12.5", """12.5,"window":"$label""""), now)["p1"]?.window
        assertEquals("week", window("weekly"))
        assertNull(window("unrecognized text"))
    }

    @Test fun disabledSourceDoesNotRunAnythingAndConnectionChangeDropsResults() = runBlocking {
        var connection = Any()
        var calls = 0
        val source = PaneQuotaSource({ connection }, { _, expected ->
            assertTrue(expected === connection)
            calls++
            connection = Any()
            0 to valid.toByteArray()
        }, wallTime = { now })
        assertNull(source.decorate(listOf(pane), null, connection) { error("disabled source") }.single().quotaReading)
        assertEquals(0, calls)
        assertNull(source.decorate(listOf(pane), "quota-source", connection) { error("connection changed") }.single().quotaReading)
        assertEquals(1, calls)
    }

    @Test fun cachesPerOccupantAndCommandAndKeepsTheLastGoodSample() = runBlocking {
        val connection = Any()
        var nano = 0L
        var calls = 0
        var result = 0 to valid.toByteArray()
        val source = PaneQuotaSource({ connection }, { _, _ -> calls++; result }, { nano }, { now })
        suspend fun shown(p: Pane = pane, command: String = "quota-source") =
            source.decorate(listOf(p), command, connection) { listOf(p) }.single().quotaReading?.usedPercent

        assertEquals(12.5, shown())
        assertEquals(12.5, shown())
        assertNull(shown(pane.copy(terminalId = "term2")))
        assertNull(shown(pane.copy(tabLabel = "probe-quota")))
        assertNull(shown(pane.copy(id = "p2")))
        assertEquals(1, calls)

        result = 1 to valid.toByteArray()
        nano = 30_000_000_000L
        assertEquals(12.5, shown())
        assertEquals(1, calls)
        nano = 300_000_000_000L
        // 2.2.32: a failed read keeps the last figure, with its own time.
        assertEquals(12.5, shown())
        assertEquals(12.5, shown())
        // Never for whoever is in the pane by then: another program, session or terminal.
        assertNull(shown(pane.copy(agent = "sample-other")))
        assertNull(shown(pane.copy(sessionId = "another-session")))
        assertNull(shown(pane.copy(terminalId = "term2")))
        assertEquals(2, calls)

        result = 0 to ByteArray(QUOTA_OUTPUT_LIMIT + 1)
        assertNull(shown(command = "different-quota-source"))
        assertEquals(3, calls)
    }

    @Test fun newOccupantGetsOneEarlyCheckAndBusyChannelRetriesAfterAMinute() = runBlocking {
        val connection = Any()
        var nano = 0L
        var calls = 0
        val source = PaneQuotaSource({ connection }, { _, _ ->
            calls++
            (if (calls == 3) NO_CHANNEL else 0) to valid.toByteArray()
        }, { nano }, { now })
        suspend fun read(seconds: Long, vararg extra: Pane) {
            nano = seconds * 1_000_000_000L
            val all = listOf(pane, *extra)
            source.decorate(all, "quota", connection) { all }
        }
        val unknown = pane.copy(id = "p2")
        read(0)
        read(59, unknown)
        assertEquals(1, calls)
        read(60, unknown)
        read(120, unknown)
        assertEquals(2, calls)
        val changed = unknown.copy(terminalId = "next")
        read(121, changed)
        read(180, changed)
        assertEquals(3, calls)
        read(181, changed)
        assertEquals(4, calls)
    }

    @Test fun quotaFromAReplacementPaneCannotLandOnThePreviousOccupant() = runBlocking {
        val connection = Any()
        val replacement = pane.copy(terminalId = "term2")
        var polls = 0
        val source = PaneQuotaSource({ connection }, { _, _ -> 0 to valid.toByteArray() }, wallTime = { now })
        val old = source.decorate(listOf(pane), "quota-source", connection) {
            polls++
            listOf(replacement)
        }
        assertNull(old.single().quotaReading)
        assertEquals(1, polls)
        assertNull(source.decorate(listOf(replacement), "quota-source", connection) {
            error("no verification needed for reused sample")
        }.single().quotaReading)
    }

    @Test fun serverConfigurationIsOptionalAndRoundTrips() {
        val saved = Server(name = "", host = "example.invalid", port = 22, user = "example", herdrPath = "")
            .copy(paneQuotaCommand = "quota-source")
        val json = saved.toJson()
        assertEquals("quota-source", Server.fromJson(json).paneQuotaCommand)
        json.remove("paneQuotaCommand")
        assertNull(Server.fromJson(json).paneQuotaCommand)
    }
}
