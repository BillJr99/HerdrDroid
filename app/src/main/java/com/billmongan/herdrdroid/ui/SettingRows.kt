package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * 2.3.5: the rows of every settings page, so that they all look and read alike: the label on the left with one short line
 * under it, the switch or the value on the right. What takes more words is behind More, or in the README.
 */

private fun Modifier.tagged(tag: String?) = if (tag == null) this else testTag(tag)

@Composable
private fun Label(label: String, note: String?, enabled: Boolean, modifier: Modifier, noteFont: FontFamily? = null) =
    Column(modifier.padding(vertical = 4.dp)) {
        Text(label, color = if (enabled) Palette.Ink else Palette.Muted, fontSize = 16.sp)
        note?.let { Text(it, color = Palette.Muted, fontSize = 13.sp, fontFamily = noteFont) }
    }

/** One switch that reads as one item: the whole row can be tapped. [more]: the long explanation, folded. [info]: the long
 * explanation behind the row's own (i) (2.3.5, the tour): no lone "More" line, and no 40 dp of air around it. */
@Composable
internal fun SettingSwitch(label: String, on: Boolean, note: String? = null, more: String? = null, tag: String? = null, enabled: Boolean = true, info: String? = null, onChange: (Boolean) -> Unit) {
    var infoOpen by rememberSaveable(label) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).tagged(tag)
            .toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f) 4.dp else 12.dp),
    ) {
        Label(label, note, enabled, Modifier.weight(1f))
        if (info != null) AboutInfoIcon(open = infoOpen, about = "About $label") { infoOpen = !infoOpen }
        Switch(checked = on, enabled = enabled, onCheckedChange = null)
    }
    if (info != null && infoOpen) SettingNote(info)
    more?.let { SettingMore(it, label) }
}

/** The (i) at the end of a row's own text: 48 dp of touch target, and the explanation only when it is open. */
@Composable
private fun AboutInfoIcon(open: Boolean, about: String, onToggle: () -> Unit) {
    IconButton(onClick = onToggle, modifier = Modifier.size(48.dp).semantics { contentDescription = about }) {
        Icon(
            Icons.Filled.Info,
            contentDescription = null,
            tint = if (open) Palette.Blue else Palette.Muted,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** A note whose long explanation opens from an (i) at the end of the note's own text (2.3.5, the tour). */
@Composable
internal fun SettingNoteInfo(text: String, info: String, about: String, tag: String? = null) {
    var open by rememberSaveable(about) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.Top) {
        SettingNote(text, tag, Modifier.weight(1f))
        AboutInfoIcon(open = open, about = "About $about") { open = !open }
    }
    if (open) SettingNote(info)
}

/** One of several choices; the caller puts them in a `selectableGroup`. */
@Composable
internal fun SettingChoice(label: String, chosen: Boolean, note: String? = null, tag: String? = null, noteFont: FontFamily? = null, onChoose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).tagged(tag).selectable(selected = chosen, role = Role.RadioButton, onClick = onChoose),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = chosen, onClick = null)
        Label(label, note, true, Modifier.weight(1f), noteFont)
    }
}

/** A row that opens a page: its name, what is set there now, and an arrow. */
@Composable
internal fun SettingLink(label: String, note: String?, tag: String? = null, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).tagged(tag).clickable(role = Role.Button, onClick = onOpen).padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Label(label, note, true, Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Palette.Muted)
    }
}

@Composable
internal fun SettingNote(text: String, tag: String? = null, modifier: Modifier = Modifier) = Text(text, color = Palette.Muted, fontSize = 13.sp, modifier = modifier.tagged(tag))

/** "More", which unfolds [text] in place. [about] tells several of them apart for a screen reader. */
@Composable
internal fun SettingMore(text: String, about: String) {
    var open by rememberSaveable(about) { mutableStateOf(false) }
    Row(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { open = !open }.semantics { contentDescription = (if (open) "Less about " else "More about ") + about },
        verticalAlignment = Alignment.CenterVertically) {
        Text(if (open) "Less" else "More", color = Palette.Blue, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
    if (open) SettingNote(text)
}
