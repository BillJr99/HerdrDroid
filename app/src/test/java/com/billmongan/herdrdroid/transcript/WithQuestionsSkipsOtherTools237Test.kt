package com.billmongan.herdrdroid.transcript

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * speed-bcdf1f8e00: only AskUserQuestion/question calls are parsed into question items. Other
 * tool calls (a shell command, say) keep their place in the chat without being handed to fromTool.
 */
class WithQuestionsSkipsOtherTools237Test {
    @Test fun aShellCallIsLeftAlone() {
        val tool = ToolItem("k", "call-1", "Bash", "ls", "command", "{}", null, null, null, ToolState.RUNNING)
        assertEquals(listOf<Item>(tool), QuestionLog.withQuestions(listOf(tool), emptyList()))
    }
}
