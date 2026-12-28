package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit

/** 2.3.5: the title of a screen. It may wrap between words; with large letters it gets smaller before a word would break ("Coordinat / or"). */
@Composable
internal fun BarTitle(text: String, fontSize: TextUnit, fontWeight: FontWeight, color: Color, modifier: Modifier = Modifier) = BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.copy(fontSize = fontSize, fontWeight = fontWeight)
    val density = LocalDensity.current
    val size = remember(text, style, density, constraints.maxWidth) {
        fun widest(at: TextUnit) = text.split(' ').maxOf { measurer.measure(it, style.copy(fontSize = at), softWrap = false, density = density).size.width }
        var at = fontSize
        while (at.value > 8f && widest(at) > constraints.maxWidth) at *= 0.95f
        at
    }
    Text(text, color = color, style = style.copy(fontSize = size), modifier = Modifier.semantics { heading() })
}
