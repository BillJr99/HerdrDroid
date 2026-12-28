package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.openWhatsNewTarget
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.WHAT_NEW

/**
 * 2.3.1: what is new in the last three versions, newest first. Each item is one sentence; a button
 * opens that feature's screen when it has one. The list itself lives in [WHAT_NEW].
 */
@Composable
fun WhatsNewScreen(vm: AppViewModel) {
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.leavePage() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink)
            }
            BarTitle("What's new", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
        }
        HorizontalDivider(color = Palette.Line)
        ScreenToast()
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(WHAT_NEW, key = { it.version }) { version ->
                Column {
                    Text(version.version, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Palette.Blue)
                    version.items.forEach { item ->
                        key(item.text) {
                            Column(Modifier.padding(top = 6.dp)) {
                                Text(item.text, fontSize = 14.5.sp, color = Palette.Ink)
                                item.target?.let { target ->
                                    TextButton(
                                        onClick = { vm.openWhatsNewTarget(target) },
                                        modifier = Modifier.testTag("whats-new-open-${target.name}"),
                                    ) { Text("Open ${target.label}") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 2.3.1: the quiet line under the title bar after an update. Tap opens the page, the x closes it
 * and the version is seen. It is a line in the layout, never a dialog and never over a card.
 */
@Composable
fun WhatsNewLine(vm: AppViewModel, version: String) {
    if (!vm.whatsNewOffer) return
    Row(
        Modifier.fillMaxWidth().background(Palette.BlueSoft).padding(start = 12.dp, end = 2.dp)
            .testTag("whats-new-line"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "What's new in $version",
            fontSize = 13.sp,
            color = Palette.Ink,
            modifier = Modifier.weight(1f).clickable { vm.openWhatsNew() }.padding(vertical = 8.dp),
        )
        IconButton(
            onClick = { vm.dismissWhatsNew() },
            modifier = Modifier.testTag("whats-new-close"),
        ) { Icon(Icons.Filled.Close, "Close What's new", tint = Palette.Ink) }
    }
}
