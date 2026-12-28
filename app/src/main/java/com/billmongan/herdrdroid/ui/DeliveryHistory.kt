package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.DeliveryReceipt
import com.billmongan.herdrdroid.DeliveryState
import com.billmongan.herdrdroid.deliveryHistoryShown

/**
 * 2.3.10: this pane's recent deliveries, newest first. A row opens the conversation the message went
 * to, so a delivery can be checked in its place. Empty when nothing is kept yet.
 */
@Composable
internal fun DeliveryHistoryList(vm: AppViewModel, paneId: String, onOpenConversation: () -> Unit) {
    val rows = vm.deliveryHistoryShown(vm.current?.id, paneId)
    if (rows.isEmpty()) return
    Column(Modifier.fillMaxWidth().testTag("delivery-history"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Deliveries", color = Palette.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        rows.forEach { receipt ->
            DeliveryHistoryRow(receipt, onOpenConversation)
        }
    }
}

/** One delivery: its state, what was sent, and why it failed when it did. */
@Composable
internal fun DeliveryHistoryRow(receipt: DeliveryReceipt, onOpenConversation: () -> Unit) {
    val failed = receipt.state == DeliveryState.FAILED || receipt.state == DeliveryState.RETRIED
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Palette.Card,
        border = BorderStroke(1.dp, if (failed) Palette.OrangeEdge else Palette.Line),
        modifier = Modifier.fillMaxWidth().clickable { onOpenConversation() }.testTag("delivery-row-${receipt.id}"),
    ) {
        Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    receipt.label,
                    color = when (receipt.state) {
                        DeliveryState.ACKNOWLEDGED, DeliveryState.DELIVERED -> Palette.Green
                        DeliveryState.FAILED, DeliveryState.RETRIED -> Palette.OrangeInk
                        DeliveryState.SENDING, DeliveryState.QUEUED -> Palette.Blue
                    },
                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
                )
                Text("Open chat", color = Palette.Blue, fontSize = 12.sp)
            }
            Text(receipt.text, color = Palette.Ink, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            receipt.note?.let { Text(it, color = Palette.OrangeInk, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}
