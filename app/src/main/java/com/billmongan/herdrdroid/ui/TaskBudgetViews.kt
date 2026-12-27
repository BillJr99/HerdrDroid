package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.budgetStoppedText
import com.billmongan.herdrdroid.budgetWindows
import com.billmongan.herdrdroid.herdr.BudgetState
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.budgetPercent
import com.billmongan.herdrdroid.herdr.budgetWindowLabel
import com.billmongan.herdrdroid.removeTaskBudget
import com.billmongan.herdrdroid.setTaskBudget
import com.billmongan.herdrdroid.taskBudget
import kotlinx.coroutines.delay

/** 2.3.2: the chat's note about its pane's quota limit: it stopped the agent, or why it can't just now. */
@Composable
internal fun TaskBudgetCard(vm: AppViewModel, pane: Pane, onContinue: () -> Unit) {
    val budget = vm.taskBudget(pane.id)?.takeIf { it.holds(pane) } ?: return
    // A reading grows old with no other change on screen.
    val tick by produceState(0, budget) { while (true) { delay(30_000); value = value + 1 } }
    val stopped = budget.state != BudgetState.ARMED
    val text = if (stopped) budgetStoppedText(budget) else {
        val reading = tick.let { vm.budgetWindows(pane).firstOrNull { r -> r.window == budget.window } }
        val limit = budgetPercent(budget.stopsAt, budget.estimated)
        when {
            reading == null || reading.old != null -> "Quota limit (stops at $limit): ${reading?.old ?: "there is no reading now"}, " +
                "so nothing will be stopped until there is a new one."
            budget.due(reading) -> "Quota limit reached (${budgetPercent(reading.percent, reading.estimated)}). " +
                "The agent isn't working, so nothing was sent."
            else -> return
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
        .border(1.dp, Palette.Orange, RoundedCornerShape(12.dp)).padding(12.dp).testTag("budget-card")) {
        Text(text, color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.polite())
        if (stopped) {
            // One above the other: both stay whole at 320 dp and large text.
            OutlinedButton(onClick = onContinue, modifier = Modifier.padding(top = 6.dp).testTag("budget-continue")) { Text("Continue") }
            OutlinedButton(onClick = { vm.removeTaskBudget(pane.id) }, modifier = Modifier.testTag("budget-leave")) { Text("Leave stopped") }
        }
    }
}

/** "Quota limit" in the chat menu: stop and ask after this much more of a window. */
@Composable
internal fun TaskBudgetDialog(vm: AppViewModel, pane: Pane, onDone: () -> Unit) {
    val windows = vm.budgetWindows(pane)
    val set = vm.taskBudget(pane.id)?.takeIf { it.holds(pane) }
    var chosen by remember(pane.id) { mutableStateOf(set?.window) }
    var typed by remember(pane.id) { mutableStateOf(set?.more?.toString() ?: "") }
    val reading = windows.firstOrNull { it.window == chosen } ?: windows.firstOrNull()
    val more = typed.toIntOrNull()?.takeIf { it in 1..100 }
    val stopsAt = if (reading != null && more != null) reading.percent + more else null
    val canSet = reading != null && reading.old == null && stopsAt != null && stopsAt <= 100
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Quota limit") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (reading == null) Text("This agent does not report its quota") else {
                    if (windows.size > 1) windows.forEach { w ->
                        key(w.window) { Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected = w.window == reading.window, role = Role.RadioButton) { chosen = w.window },
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = w.window == reading.window, onClick = null)
                            Text(budgetWindowLabel(w.window), modifier = Modifier.padding(start = 8.dp))
                        } }
                    }
                    val name = budgetWindowLabel(reading.window)
                    Text("Now: ${budgetPercent(reading.percent, reading.estimated)} of the $name." +
                        (reading.old?.let { " No limit can be set: $it." } ?: ""), modifier = Modifier.testTag("budget-now"))
                    Text("Stop and ask after")
                    OutlinedTextField(
                        value = typed, onValueChange = { typed = it.filter(Char::isDigit).take(3) }, singleLine = true,
                        suffix = { Text("%") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("budget-percent")
                            .semantics { contentDescription = "Stop and ask after, percent of the $name" },
                    )
                    Text("of the $name, counted from now.")
                    stopsAt?.let {
                        Text(if (it > 100) "That is more than is left in this window."
                            else "Stops at ${budgetPercent(it, reading.estimated)}.", modifier = Modifier.testTag("budget-stops"))
                    }
                }
                set?.let { Text("Set now: stops at ${budgetPercent(it.stopsAt, it.estimated)} of the ${budgetWindowLabel(it.window)}.", color = Palette.Muted, fontSize = 13.sp) }
                Text("The figure is for the whole account, so other agents count too.", color = Palette.Muted, fontSize = 13.sp)
                Text("It stops the agent once and types nothing. It works while this server is the open one and the app is open " +
                    "or watching in the background. It does not work when the app is closed.", color = Palette.Muted, fontSize = 13.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = canSet, modifier = Modifier.testTag("budget-set"),
                onClick = { if (reading != null && more != null && vm.setTaskBudget(pane.id, reading.window, more)) onDone() }) { Text("Set") }
        },
        dismissButton = {
            Row {
                if (set != null) TextButton(onClick = { vm.removeTaskBudget(pane.id); onDone() }, modifier = Modifier.testTag("budget-none")) { Text("No limit") }
                TextButton(onClick = onDone) { Text("Cancel") }
            }
        },
    )
}
