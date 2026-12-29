package com.billmongan.herdrdroid.tour

import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.structuredStepDraftRows
import org.json.JSONArray
import org.json.JSONObject

/** An open agent call the fake stages: the tool_use with no tool_result, so the app reads it as still running. */
internal fun ask(name: String, input: JSONObject) = JSONArray(listOf("ask", name, input))

private fun fourStepAsk(): JSONObject {
    fun step(header: String, question: String, labels: List<String>, multi: Boolean = false) = JSONObject()
        .put("header", header)
        .put("question", question)
        .put("multiSelect", multi)
        .put("options", JSONArray(labels.mapIndexed { i, label ->
            JSONObject().put("label", label).put("description", "Use sample choice ${i + 1} in this fixture.")
        }))
    val repeated = "This invented scenario compares ordinary choices for a public fixture."
    return JSONObject().put("questions", JSONArray(listOf(
        step("Sample 1", "choose the options for the sample case. $repeated $repeated $repeated $repeated This invented scenario compares", listOf("Option 1.1", "Option 1.2", "Option 1.3", "Type something.", "Chat about this")),
        step("Sample 2", "choose the options for the sample case. This invented scenario compares ordinary choices for a public fixture. This invented scenario compares ordinary choices for a public fixture. This invented scenario compares ordinary choices for a public fixture", listOf("Option 2.1", "Option 2.2", "Option 2.3", "Type something.", "Chat about this")),
        step("Sample 3", "choose the options for the sample case. This invented scenario compares ordinary", listOf("Option 3.1", "Option 3.2", "Option 3.3", "Type something.", "Chat about this")),
        step("Sample 4", "choose the options for the sample case. This invented scenario compares ordinary choices for a public fixture. This invented scenario compares ordinary choices for a public fixture. This invented scenario compares ordinary choices for a public fixture. This invented scenario compares ordinary", listOf("Option 4.1", "Option 4.2", "Option 4.3", "Type something.", "Chat about this"), multi = true),
    )))
}

internal val structuredDraftsScene = Scene("structured-drafts", mapOf(HARBOR to scene(
    pane("w1:p1", "writer", status = "blocked",
        screen = "draft-tab-1",
        chat = listOf(
            user("Pick the sample options for the demo."),
            ask("AskUserQuestion", fourStepAsk()),
        ),
        then = listOf(
            after("right", "draft-tab-2", "blocked"),
            after("right", "draft-tab-3", "blocked"),
            after("left", "draft-tab-2", "blocked"),
            after("left", "draft-tab-1", "blocked"),
            after("enter", "draft-answer-2", "blocked"),
            after("enter", "draft-answer-2", "blocked"),
            after("enter", "draft-answer-3", "blocked"),
        ))))) {
    val answers = key("w1:p1", "enter")
    part("sign in") { signIn() }
    part("a four-step question") {
        // Opening the pane loads the call ID from its transcript. The question card
        // can show the same labels from the terminal alone, but cannot draft from them.
        openPane("w1:p1")
        untilShown("four verified draft steps in the writer transcript") {
            onScreen { check(vm.structuredStepDraftRows(HARBOR, "w1:p1", null).size == 4) }
        }
        at(Screen.Questions); settle(3_000)
        see("Question 1", "Sample 1"); picture("question")
    }
    part("save a draft for a later step") {
        // Step two is index 1: the tag is draft-step-<step>-<label>.
        goTag("draft-step-1-Option 2.1"); settle(1_500)
        see("Draft saved: Option 2.1"); picture("draft saved")
    }
    part("the draft stays when rows change") {
        go("Sample 3")
        arrived("two steps forward", times = 2, test = key("w1:p1", "right"))
        see("Question 3")
        see("Draft saved: Option 2.1"); picture("other row")
        go("Sample 1")
        arrived("two steps back", times = 2, test = key("w1:p1", "left"))
        see("Question 1")
        see("Draft saved: Option 2.1"); picture("draft kept")
    }
    part("answer step one, the draft goes live") {
        go("Option 1.1"); settle(2_000)
        arrived("step one's answer at the agent", test = answers)
        see("Send drafted answer", "This step is on screen now"); picture("draft live")
    }
    part("a refused send keeps the words") {
        goTag("send-step-draft-1"); settle(2_000)
        arrived("the drafted choice at the agent, twice", times = 2, test = answers)
        // The live row shows the Send button in place of the saved-choice label.
        see("Send drafted answer")
        onScreen {
            check(vm.structuredStepDraftRows(HARBOR, "w1:p1", null).single { it.identity.step == 1 }.draft?.choice?.label == "Option 2.1")
        }
        picture("kept for retry")
    }
    part("retry sends it") {
        goTag("send-step-draft-1"); settle(2_000)
        arrived("the drafted choice at the agent, three times", times = 3, test = answers)
        see("Question 3")
        untilShown("confirmed draft cleared") {
            onScreen { check(vm.structuredStepDraftRows(HARBOR, "w1:p1", null).single { it.identity.step == 1 }.draft == null) }
            check(!shows("Draft saved: Option 2.1"))
        }
        picture("sent")
    }
}
