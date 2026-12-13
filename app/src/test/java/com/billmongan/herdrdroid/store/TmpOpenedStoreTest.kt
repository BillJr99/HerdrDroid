package com.billmongan.herdrdroid.store

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S5a unit tests for [TmpOpenedCodec] and [TmpOpenedStore]: versioned round-trip serialization,
 * strict type checks without coercion, corrupt-item isolation, deduplication, and bounded storage.
 */
class TmpOpenedStoreTest {
    @Test fun roundTripsAllFieldsIncludingOptionalNulls() {
        val records = listOf(
            TmpOpenedRecord(
                serverId = "srv-a",
                tabId = "w2:t101",
                label = "pi-tmp1",
                paneId = "w2:p101",
                originPaneId = "p1",
                sentAtWallMs = 1_700_000_000_000L,
                offered = true,
                dismissed = false,
            ),
            TmpOpenedRecord(
                serverId = "srv-b",
                tabId = "w2:t102",
                label = "omp-tmp2",
                paneId = null,
                originPaneId = null,
                sentAtWallMs = 0L,
                offered = false,
                dismissed = true,
            ),
        )
        val encoded = TmpOpenedCodec.encode(records)
        val decoded = TmpOpenedCodec.decode(encoded)
        assertEquals(records, decoded)
        assertNull(decoded[1].paneId)
        assertNull(decoded[1].originPaneId)
    }

    @Test fun malformedOrWrongVersionPayloadsReturnEmpty() {
        assertTrue(TmpOpenedCodec.decode(null).isEmpty())
        assertTrue(TmpOpenedCodec.decode("").isEmpty())
        assertTrue(TmpOpenedCodec.decode("{not-json").isEmpty())
        assertTrue(TmpOpenedCodec.decode("[]").isEmpty())
        assertTrue(TmpOpenedCodec.decode("""{"v":2,"items":[]}""").isEmpty())
        assertTrue(TmpOpenedCodec.decode("""{"v":"1","items":[]}""").isEmpty())
        assertTrue(TmpOpenedCodec.decode("""{"v":1,"items":{}}""").isEmpty())
    }

    @Test fun rejectsTypeCoercionAndKeepsValidSiblings() {
        fun base(
            serverId: Any = "srv-a",
            tabId: Any = "w2:t1",
            label: Any = "pi-tmp1",
            paneId: Any? = "p1",
            originPaneId: Any? = "p0",
            sentAt: Any = 1234L,
            offered: Any = false,
            dismissed: Any = false,
        ) = JSONObject()
            .put("serverId", serverId)
            .put("tabId", tabId)
            .put("label", label)
            .put("paneId", paneId ?: JSONObject.NULL)
            .put("originPaneId", originPaneId ?: JSONObject.NULL)
            .put("sentAt", sentAt)
            .put("offered", offered)
            .put("dismissed", dismissed)

        val valid = base(tabId = "w2:t-valid", label = "pi-tmp9", sentAt = 5000L, offered = true)
        val arr = JSONArray()
            .put("not-an-object")
            .put(base(serverId = 42))
            .put(base(tabId = true))
            .put(base(label = ""))
            .put(base(paneId = 123))
            .put(base(originPaneId = JSONObject()))
            .put(base(sentAt = "1234"))
            .put(base(sentAt = -1L))
            .put(base(sentAt = 12.5))
            .put(base(offered = "true"))
            .put(base(dismissed = 1))
            .put(valid)
        val payload = JSONObject().put("v", TmpOpenedCodec.SCHEMA_VERSION).put("items", arr).toString()

        val decoded = TmpOpenedCodec.decode(payload)
        assertEquals(
            listOf(TmpOpenedRecord("srv-a", "w2:t-valid", "pi-tmp9", "p1", "p0", 5000L, offered = true, dismissed = false)),
            decoded,
        )
    }

    @Test fun deduplicatesByServerAndTabAndCapsSize() {
        val first = TmpOpenedRecord("srv-a", "w2:t1", "pi-tmp1", sentAtWallMs = 100L)
        val updated = TmpOpenedRecord("srv-a", "w2:t1", "pi-tmp1", paneId = "p9", sentAtWallMs = 200L, offered = true)
        assertEquals(listOf(updated), TmpOpenedCodec.decode(TmpOpenedCodec.encode(listOf(first, updated))))

        val many = (1..80).map { i ->
            TmpOpenedRecord("srv-a", "w2:t$i", "pi-tmp$i", sentAtWallMs = i.toLong())
        }
        val capped = TmpOpenedCodec.decode(TmpOpenedCodec.encode(many))
        assertEquals(TmpOpenedCodec.MAX_RECORDS, capped.size)
        assertEquals("w2:t17", capped.first().tabId)
        assertEquals("w2:t80", capped.last().tabId)
    }

    @Test fun storePersistsThroughReadAndWriteHooks() {
        var backing: String? = null
        val store = TmpOpenedStore({ backing }, { backing = it })
        assertTrue(store.load().isEmpty())

        val records = listOf(TmpOpenedRecord("srv-1", "w2:t10", "pi-tmp1", "p10", "p1", 42_000L, offered = false, dismissed = false))
        store.save(records)
        assertEquals(records, store.load())
    }
}
