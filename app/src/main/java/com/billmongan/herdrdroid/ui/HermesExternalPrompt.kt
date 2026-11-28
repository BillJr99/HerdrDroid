package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONArray

private val approvalLabels = linkedMapOf(
    "once" to "Allow once",
    "session" to "Allow for this session",
    "always" to "Always allow",
    "deny" to "Deny",
)

@Composable
internal fun ExternalHermesApproval(
    title: String,
    command: String?,
    description: String?,
    choices: List<String>,
    enabled: Boolean,
    status: String?,
    actionsAvailable: Boolean = true,
    answer: (String, Boolean) -> Unit,
) {
    val completeCommand = command?.takeIf { it.isNotBlank() }
    var confirm by remember(completeCommand, choices, enabled, actionsAvailable) { mutableStateOf<String?>(null) }
    ExternalHermesPromptSurface {
        Text(title.ifBlank { "Hermes needs approval" }, fontWeight = FontWeight.SemiBold, color = Palette.Ink)
        description?.takeIf { it.isNotBlank() }?.let { Text(it, color = Palette.Ink) }
        if (completeCommand == null) {
            Text(
                if (actionsAvailable) "The full command is unavailable. You can deny this request here."
                else "The full command is unavailable.",
                color = Palette.OrangeInk,
            )
        } else {
            CodeBlock(completeCommand, "sh", 13f)
        }
        if (!actionsAvailable) {
            Text("Approvals need the herdr-bridge plugin. Install or update it, or answer in the original conversation.", color = Palette.Muted)
            return@ExternalHermesPromptSurface
        }
        for ((choice, label) in approvalLabels) {
            if (choice !in choices || (completeCommand == null && choice != "deny")) continue
            OutlinedButton(
                onClick = {
                    if (choice == "session" || choice == "always") confirm = choice
                    else answer(choice, false)
                },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(label) }
        }
        status?.let { Text(it, color = Palette.Muted) }
    }
    confirm?.let { choice ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (choice == "always") "Always allow this approval?" else "Allow for this session?") },
            text = {
                Text(if (choice == "always") {
                    "This adds matching commands to Hermes's permanent allowlist. Hermes may run them in future sessions without asking again."
                } else {
                    "Hermes may run matching commands again in this session without asking."
                })
            },
            confirmButton = {
                TextButton(enabled = enabled, onClick = {
                    confirm = null
                    answer(choice, true)
                }) { Text("Confirm approval") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun ExternalHermesClarify(
    title: String,
    description: String?,
    choices: List<String>,
    multiSelect: Boolean,
    enabled: Boolean,
    status: String?,
    actionsAvailable: Boolean = true,
    answer: (String) -> Unit,
) {
    var selected by remember(choices, multiSelect) { mutableStateOf(emptySet<String>()) }
    var typed by remember(choices, title) { mutableStateOf("") }
    ExternalHermesPromptSurface {
        Text(title.ifBlank { "Hermes is asking" }, fontWeight = FontWeight.SemiBold, color = Palette.Ink)
        description?.takeIf { it.isNotBlank() && it != title }?.let { Text(it, color = Palette.Ink) }
        if (!actionsAvailable) {
            Text("Answers need the herdr-bridge plugin. Install or update it, or answer in the original conversation.", color = Palette.Muted)
            return@ExternalHermesPromptSurface
        }
        for (choice in choices.distinct()) {
            FilterChip(
                selected = choice in selected,
                enabled = enabled,
                label = { Text(choice) },
                onClick = {
                    typed = ""
                    selected = when {
                        !multiSelect -> setOf(choice)
                        choice in selected -> selected - choice
                        else -> selected + choice
                    }
                },
            )
        }
        if (!multiSelect || choices.isEmpty()) {
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it; selected = emptySet() },
                label = { Text("Your answer") },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Button(
            enabled = enabled && (selected.isNotEmpty() || typed.isNotBlank()),
            onClick = {
                val value = when {
                    typed.isNotBlank() -> typed
                    multiSelect -> JSONArray(choices.distinct().filter { it in selected }).toString()
                    else -> selected.single()
                }
                answer(value)
            },
        ) { Text("Answer") }
        TextButton(enabled = enabled, onClick = { answer("") }) { Text("Skip") }
        status?.let { Text(it, color = Palette.Muted) }
    }
}

@Composable
private fun ExternalHermesPromptSurface(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Palette.Card,
        border = BorderStroke(2.dp, Palette.Orange),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}
