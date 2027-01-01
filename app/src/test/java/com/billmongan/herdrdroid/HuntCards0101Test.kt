package com.billmongan.herdrdroid

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ui.ApprovalForm
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h1000dp")
class HuntCards0101Test {
    @get:Rule(order = OUTERMOST_RULE) val idle = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun rotationKeepsTheWholeCommandOpen() {
        val rig = AskRig()
        try {
            val long = (1..20).joinToString("\n") { "echo $it" }
            rig.a.ask("Q-1", command = long, cut = true)
            rig.a.whole["Q-1"] = long
            rig.read()
            val restore = StateRestorationTester(rule)
            restore.setContent { ApprovalForm(rig.vm, "list", rig.vm.waiting.open(), 900.dp) }
            rule.onNodeWithTag("ask-show").performClick()
            rule.onNodeWithTag("ask-command").assertTextContains("echo 20", substring = true)
            restore.emulateSavedInstanceStateRestore()
            rule.onNodeWithTag("ask-command").assertTextContains("echo 20", substring = true)
        } finally { rig.close() }
    }
}
