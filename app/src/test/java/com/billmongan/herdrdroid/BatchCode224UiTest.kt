package com.billmongan.herdrdroid

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ui.ApprovalForm
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h1100dp")
class BatchCode224UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun firstMarkKeepsBothTargetsStill() {
        val rig = AskRig(BatchCode224Test.Tool())
        try {
            rig.a.ask("Q-1")
            rig.read()
            rule.setContent { ApprovalForm(rig.vm, "list", rig.vm.waiting.open(), 900.dp) }
            fun bounds() = listOf("ask-approve", "ask-deny").map { rule.onNodeWithTag(it).getUnclippedBoundsInRoot() }
            val before = bounds()
            rule.onNodeWithTag("ask-deny").performClick()
            rule.onNodeWithTag("send-marked").assertExists()
            assertEquals(before, bounds())
        } finally { rig.close() }
    }

    @Test fun confirmationNamesTheChoiceAndMasksInput() {
        val rig = AskRig(BatchCode224Test.Tool())
        try {
            rig.a.ask("Q-1")
            rig.read()
            rule.setContent { ApprovalForm(rig.vm, "list", rig.vm.waiting.open(), 900.dp) }
            rule.onNodeWithTag("ask-approve").performClick()
            rule.onNodeWithTag("send-marked").performClick()
            rule.onNodeWithText("Approve 1, deny 0").assertExists()
            rule.onNodeWithText("Approve: Makes Q-1.").assertExists()
            rule.onNodeWithTag("code-field").assertIsFocused().performTextInput("123")
            val field = rule.onNodeWithTag("code-field").fetchSemanticsNode()
            assertEquals("•••", field.config[SemanticsProperties.EditableText].text)
            assertEquals(3, field.config[SemanticsProperties.Text].count { it.text == "•" })
        } finally { rig.close() }
    }
}
