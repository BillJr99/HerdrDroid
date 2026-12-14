package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.font.FontFamily
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * hd2217-chat-queued round 2 (cheap review H1): a held send is removable, so it is
 * not in the chat's pending list; its "Not sent yet" note must still show.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w392dp-h760dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HeldNote2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun heldNoteShowsWithNoPendingBubbles() {
        rule.setContent {
            MaterialTheme {
                TranscriptChat(
                    rows = emptyList(),
                    working = false,
                    workingLabel = "",
                    agentName = "Claude",
                    pending = emptyList(),
                    more = false,
                    size = 16f,
                    family = FontFamily.Default,
                    actions = ChatActions(
                        onQuote = {},
                        heldNote = "Not sent yet: a question is open in it; answer it first",
                    ),
                    state = rememberLazyListState(),
                )
            }
        }
        rule.onNodeWithText("Not sent yet: a question is open in it; answer it first").assertIsDisplayed()
    }

    @Test fun bothNotesRenderWhenTypedAndHeldSendsCoexist() {
        rule.setContent {
            MaterialTheme {
                TranscriptChat(
                    rows = emptyList(),
                    working = true,
                    workingLabel = "",
                    agentName = "Claude",
                    pending = listOf("typed text" to 1_000L),
                    more = false,
                    size = 16f,
                    family = FontFamily.Default,
                    actions = ChatActions(
                        onQuote = {},
                        queuedNote = "Queued in Claude · it reads these when its current step ends",
                        heldNote = "Not sent yet: a question is open in it; answer it first",
                    ),
                    state = rememberLazyListState(),
                )
            }
        }
        rule.onNodeWithText("Not sent yet: a question is open in it; answer it first").assertIsDisplayed()
        rule.onNodeWithText("Queued in Claude · it reads these when its current step ends").assertIsDisplayed()
    }
}
