package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 2.3.0: drawn over the screen. It has no button and takes no tap; a screen reader says it ([polite]). */
@Composable
internal fun BoxScope.WarningToast(text: String?) {
    if (text == null) return
    val shape = RoundedCornerShape(12.dp)
    Text(text, color = Palette.OrangeInk, fontSize = 14.sp,
        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth()
            .background(Palette.OrangeSoft, shape).border(1.dp, Palette.Orange, shape).padding(14.dp).polite().testTag("toast"))
}
