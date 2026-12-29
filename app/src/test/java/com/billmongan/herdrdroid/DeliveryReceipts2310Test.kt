package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.DeliveryHistoryRow
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.10 (card hd2310-receipts): a queued message keeps a delivery receipt, scoped to its server and
 * pane, that moves queued -> sending -> delivered -> acknowledged only on log evidence, or failed and
 * retried. No state is recorded twice, so a history cannot claim a duplicate send.
 */
private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
private val otherServer = server.copy(id = "other")

private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

private fun state(vm: AppViewModel, name: String, value: Any?) {
    @Suppress("UNCHECKED_CAST")
    (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value
}

@RunWith(AndroidJUnit4::class)
class DeliveryReceipts2310Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private class Fixture {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        init {
            state(vm, "current", server)
            state(vm, "link", Link.CONNECTED)
        }
        fun queue(text: String, paneId: String = "p1"): AppViewModel.QueuedPrompt {
            assertTrue(vm.enqueue(paneId, text))
            return vm.queued.single { it.text == text }
        }
        fun history(paneId: String = "p1", serverId: String? = server.id) = vm.deliveryHistory(serverId, paneId)
        fun tearDown() {
            vm.viewModelScope.cancel()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test fun enqueueRecordsAQueuedReceiptForItsPaneOnly() {
        val f = Fixture()
        try {
            f.queue("one")
            f.queue("two", "p2")
            assertEquals(listOf("Queued"), f.history().map { it.label })
            assertEquals(listOf("one"), f.history().map { it.text })
            assertEquals(listOf("Queued"), f.history("p2").map { it.label })
            assertTrue("another pane has none", f.history("p3").isEmpty())
        } finally { f.tearDown() }
    }

    @Test fun samePaneIdOnAnotherServerHasNoReceipts() {
        val f = Fixture()
        try {
            f.queue("one")
            assertTrue(f.history(serverId = otherServer.id).isEmpty())
        } finally { f.tearDown() }
    }

    @Test fun aSecondAttemptWhileSendingIsNotRecordedAsADuplicate() {
        val f = Fixture()
        try {
            val row = f.queue("one")
            f.vm.markSending(row.id)
            f.vm.markSending(row.id)
            val r = f.history().single()
            assertEquals(DeliveryState.SENDING, r.state)
            assertEquals(1, r.attempts)
        } finally { f.tearDown() }
    }

    @Test fun deliveredNeverBecomesSendingAgain() {
        val f = Fixture()
        try {
            val row = f.queue("one")
            f.vm.markSending(row.id)
            f.vm.markDelivered(row.id)
            f.vm.markSending(row.id)
            val r = f.history().single()
            assertEquals(DeliveryState.DELIVERED, r.state)
            assertEquals(1, r.attempts)
            assertEquals("Delivered", r.label)
        } finally { f.tearDown() }
    }

    @Test fun aFailureThenANewAttemptIsARetryNotADuplicate() {
        val f = Fixture()
        try {
            val row = f.queue("one")
            f.vm.markSending(row.id)
            f.vm.markFailed(row.id, "no shell mode")
            assertEquals(DeliveryState.FAILED, f.history().single().state)
            f.vm.markSending(row.id)
            val r = f.history().single()
            assertEquals(DeliveryState.RETRIED, r.state)
            assertEquals(2, r.attempts)
            assertEquals("Retry 2", r.label)
            assertEquals("no shell mode", r.note)
        } finally { f.tearDown() }
    }

    @Test fun aRetryThatLeavesTheQueueIsShownWithItsFailureReason() {
        val f = Fixture()
        try {
            val row = f.queue("one")
            f.vm.markSending(row.id)
            f.vm.markFailed(row.id, "no shell mode")
            f.vm.markSending(row.id)
            f.vm.markSending(row.id)
            val r = f.history().single()
            assertEquals(DeliveryState.RETRIED, r.state)
            assertEquals(3, r.attempts)
            assertEquals("Retry 3", r.label)
            assertEquals("the earlier failure is not forgotten", "no shell mode", r.note)
            assertTrue("a live retry is the queue row, not history", f.vm.deliveryHistoryShown(server.id, "p1").isEmpty())
            f.vm.leaveQueue(row.id)
            val shown = f.vm.deliveryHistoryShown(server.id, "p1")
            assertEquals(listOf("Retry 3"), shown.map { it.label })
            assertEquals("no shell mode", shown.single().note)
        } finally { f.tearDown() }
    }

    @Test fun acknowledgementByRowIdDoesNotAcknowledgeAnIdenticalCopy() {
        val f = Fixture()
        try {
            val one = f.queue("ok")
            val two = f.queue("ok")
            listOf(one, two).forEach { f.vm.markSending(it.id); f.vm.markDelivered(it.id) }
            f.vm.markAcknowledged(one.id)
            assertEquals(DeliveryState.ACKNOWLEDGED, f.history().first { it.id == one.id }.state)
            assertEquals("the identical newer copy keeps its delivered state", DeliveryState.DELIVERED, f.history().first { it.id == two.id }.state)
            f.vm.markAcknowledged(two.id)
            assertEquals(DeliveryState.ACKNOWLEDGED, f.history().first { it.id == two.id }.state)
        } finally { f.tearDown() }
    }

    @Test fun onlyMatchingLogEvidenceAcknowledgesADeliveredReceipt() {
        val f = Fixture()
        try {
            val one = f.queue("one")
            val two = f.queue("two")
            f.vm.markSending(one.id); f.vm.markDelivered(one.id)
            f.vm.markSending(two.id); f.vm.markDelivered(two.id)
            f.vm.markAcknowledged(server.id, "p1", "one")
            assertEquals(DeliveryState.ACKNOWLEDGED, f.history().first { it.id == one.id }.state)
            assertEquals("Acknowledged", f.history().first { it.id == one.id }.label)
            assertEquals("a different text keeps its delivered state", DeliveryState.DELIVERED, f.history().first { it.id == two.id }.state)
            f.vm.markAcknowledged(otherServer.id, "p1", "two")
            assertEquals("another server's evidence counts for nothing", DeliveryState.DELIVERED, f.history().first { it.id == two.id }.state)
        } finally { f.tearDown() }
    }

    @Test fun theHistoryListLeavesOutRowsStillQueued() {
        val f = Fixture()
        try {
            val row = f.queue("one")
            assertTrue(f.vm.deliveryHistoryShown(server.id, "p1").isEmpty())
            f.vm.markSending(row.id)
            f.vm.markDelivered(row.id)
            f.vm.leaveQueue(row.id, delivered = true)
            assertEquals(listOf("Delivered"), f.vm.deliveryHistoryShown(server.id, "p1").map { it.label })
        } finally { f.tearDown() }
    }

    @Test fun leaveQueueMarksTheReceiptDelivered() {
        val f = Fixture()
        try {
            val row = f.queue("one")
            f.vm.markSending(row.id)
            f.vm.leaveQueue(row.id, delivered = true)
            assertEquals(DeliveryState.DELIVERED, f.history().single().state)
        } finally { f.tearDown() }
    }
}

/** The history row shows the state and opens the conversation on a tap. */
@RunWith(AndroidJUnit4::class)
class DeliveryHistoryRow2310Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun acknowledgedRowShowsStateAndTextAndOpensTheConversation() {
        var opened = false
        val receipt = DeliveryReceipt(7, "fixture", "p1", "finish the sample", DeliveryState.ACKNOWLEDGED, 1, 0L, 0L)
        rule.setContent { DeliveryHistoryRow(receipt) { opened = true } }
        rule.onNodeWithText("Acknowledged").assertIsDisplayed()
        rule.onNodeWithText("finish the sample").assertIsDisplayed()
        rule.onNodeWithText("Open chat").performClick()
        assertTrue(opened)
    }

    @Test fun failedRowShowsWhyItFailed() {
        rule.setContent {
            DeliveryHistoryRow(DeliveryReceipt(8, "fixture", "p1", "run it", DeliveryState.FAILED, 1, 0L, 0L, "no shell mode")) {}
        }
        rule.onNodeWithText("Failed").assertIsDisplayed()
        rule.onNodeWithText("no shell mode").assertIsDisplayed()
    }
}
