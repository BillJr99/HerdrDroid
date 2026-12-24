package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The toast text for the current page, provided once at the app's root. A page draws [ScreenToast] under its own
 * title row, so the note never covers that row, its buttons, the status bar, the message box or the answer buttons.
 */
internal val LocalToast = staticCompositionLocalOf<String?> { null }

/** A short note on its own line below the title row: takes its space, wraps, and takes no tap. A reader says it. */
@Composable
internal fun ScreenToast() {
    val text = LocalToast.current ?: return
    val shape = RoundedCornerShape(12.dp)
    Text(text, color = Palette.OrangeInk, fontSize = 14.sp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .background(Palette.OrangeSoft, shape).border(1.dp, Palette.Orange, shape).padding(14.dp)
            .polite().testTag("toast"))
}
