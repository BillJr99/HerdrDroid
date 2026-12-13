package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.cogload.CogloadAction
import com.billmongan.herdrdroid.cogload.CogloadPluginStatus
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1100dp")
class CogloadScreen2216UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun pane(id: String, agent: String, tab: String = agent) = Pane(
        id = id, tabId = "t-$id", workspaceId = "w1", agent = agent, status = Status.IDLE,
        title = tab, cwd = "/work", tabLabel = tab,
    )

    @Test fun dropdownShowsOpenAgentPanesAndExcludesShellsAndSelectsPerServer() {
        var coordinator by mutableStateOf("claude")
        val panes = listOf(
            pane("p1", "claude", "claude"),
            pane("p2", "codex", "codex-2"),
        )
        rule.setContent {
            CogloadBody(
                coordinator = coordinator,
                candidates = panes,
                serverLabel = "server-a",
                quiet = false,
                section = "Status",
                summary = "Needs you: 0.",
                lines = emptyList(),
                actions = emptyList(),
                draft = "",
                notice = null,
                pluginNote = null,
                sendEnabled = false,
                onSection = {},
                onQuiet = {},
                onCoordinator = { coordinator = it },
                onDraft = {},
                onSend = {},
                onDictate = {},
                onRefresh = {},
                onMark = {},
                onCancel = {},
                onMerge = {},
                onMenu = {},
                onBack = {},
            )
        }

        rule.onNodeWithText("Coordinator pane (server-a)").assertExists()
        rule.onNodeWithText("Hold automatic messages for 15 minutes").assertExists()
        rule.onNodeWithText("Quiet while I type").assertDoesNotExist()
        rule.onNodeWithTag("cogload-coordinator-dropdown").performClick()
        rule.onNodeWithTag("cogload-coordinator-option-p1").assertExists()
        rule.onNodeWithText("Codex · codex-2").assertExists()
        rule.onNodeWithTag("cogload-coordinator-option-p2").performClick()
        rule.runOnIdle { assertEquals("codex", coordinator) }
    }

    @Test fun emptyCandidatesShowsEmptyDropdownMessage() {
        rule.setContent {
            CogloadBody(
                coordinator = "claude",
                candidates = emptyList(),
                serverLabel = "workbox",
                quiet = false,
                section = "Status",
                summary = "Empty.",
                lines = emptyList(),
                actions = emptyList(),
                draft = "",
                notice = null,
                pluginNote = null,
                sendEnabled = false,
                onSection = {},
                onQuiet = {},
                onCoordinator = {},
                onDraft = {},
                onSend = {},
                onDictate = {},
                onRefresh = {},
                onMark = {},
                onCancel = {},
                onMerge = {},
                onMenu = {},
                onBack = {},
            )
        }
        rule.onNodeWithTag("cogload-coordinator-dropdown").performClick()
        rule.onNodeWithText("No open agent panes on this server").assertExists()
    }

    @Test fun installUpdateProgressAndRetryControlsWorkAndShowErrors() {
        var status by mutableStateOf(CogloadPluginStatus.NOT_INSTALLED)
        var progress by mutableStateOf<String?>(null)
        var error by mutableStateOf<String?>(null)
        var installs = 0
        var retries = 0

        rule.setContent {
            CogloadBody(
                coordinator = "claude",
                candidates = emptyList(),
                serverLabel = "server-a",
                quiet = false,
                section = "Status",
                summary = "Summary.",
                lines = emptyList(),
                actions = emptyList(),
                draft = "",
                notice = null,
                pluginNote = null,
                sendEnabled = false,
                pluginStatus = status,
                installedVersion = "0.9.0",
                bundledVersion = "1.0.0",
                installProgress = progress,
                installError = error,
                onSection = {},
                onQuiet = {},
                onCoordinator = {},
                onDraft = {},
                onSend = {},
                onDictate = {},
                onRefresh = {},
                onMark = {},
                onCancel = {},
                onMerge = {},
                onInstallPlugin = { installs += 1 },
                onRetryInstall = { retries += 1 },
                onMenu = {},
                onBack = {},
            )
        }

        rule.onNodeWithTag("cogload-install-plugin").performClick()
        rule.runOnIdle { assertEquals(1, installs) }

        progress = "Uploading cogload.py (1/3)..."
        rule.onNodeWithTag("cogload-install-progress").assertExists()
        rule.onNodeWithText("Uploading cogload.py (1/3)...").assertExists()

        progress = null
        error = "Uploading cogload.py: disk full"
        rule.onNodeWithTag("cogload-install-error").assertExists()
        rule.onNodeWithTag("cogload-install-retry").performClick()
        rule.runOnIdle { assertEquals(1, retries) }

        error = null
        status = CogloadPluginStatus.UPDATE_AVAILABLE
        rule.onNodeWithTag("cogload-update-plugin").performClick()
        rule.runOnIdle { assertEquals(2, installs) }
    }

    @Test fun sectionSubtitlesAndHelpDialogExplainEveryButtonAndOption() {
        var section by mutableStateOf("Status")
        var helpOpen by mutableStateOf(false)

        rule.setContent {
            CogloadBody(
                coordinator = "claude",
                candidates = emptyList(),
                serverLabel = "server-a",
                quiet = false,
                section = section,
                summary = "Summary.",
                lines = listOf("Row 1"),
                actions = listOf(CogloadAction("q1", "claude", "cancel", "Cancel q1")),
                draft = "",
                notice = null,
                pluginNote = null,
                sendEnabled = false,
                onSection = { section = it },
                onQuiet = {},
                onCoordinator = {},
                onDraft = {},
                onSend = {},
                onDictate = {},
                onRefresh = {},
                onMark = {},
                onCancel = {},
                onMerge = {},
                onHelp = { helpOpen = true },
                onMenu = {},
                onBack = {},
            )
        }

        rule.onNodeWithTag("cogload-section-help").assertExists()
        section = "Needs you"
        rule.onNodeWithText("Moves your last-look mark to now so finished items clear.").assertExists()
        section = "Queue"
        rule.onNodeWithText("Cancel drops one waiting message; Merge combines everything queued for a tab into one send.").assertExists()
        section = "To coordinator"
        rule.onNodeWithText("Dictate captures voice into the draft; Send runs chat delivery checks and keeps the draft until delivered.").assertExists()

        rule.onNodeWithTag("cogload-help-button").performClick()
        rule.runOnIdle {
            if (helpOpen) Unit
        }
        assertEquals(true, helpOpen)
    }

    @Test fun confirmAndHelpDialogsShowDetailsAndHandleDismissAndConfirm() {
        var openConfirm by mutableStateOf(true)
        var confirmed = 0
        var openHelp by mutableStateOf(true)
        rule.setContent {
            if (openConfirm) {
                CogloadInstallConfirmDialog(
                    isUpdate = false,
                    serverLabel = "server-a",
                    user = "fixture",
                    installedVersion = null,
                    bundledVersion = "1.0.0",
                    onConfirm = { confirmed += 1; openConfirm = false },
                    onDismiss = { openConfirm = false },
                )
            }
            if (openHelp) {
                CogloadHelpDialog(onDismiss = { openHelp = false })
            }
        }
        rule.onNodeWithTag("cogload-install-confirm").assertExists()
        rule.onNodeWithText("Install").performClick()
        rule.runOnIdle { assertEquals(1, confirmed) }

        rule.onNodeWithText("Coordinator help").assertExists()
        rule.onNodeWithText("Install / Update plugin").assertExists()
        rule.onNodeWithText("Needs you & Mark seen").assertExists()
        rule.onNodeWithText("Queue, Cancel & Merge").assertExists()
        rule.onNodeWithText("Decisions").assertExists()
        rule.onNodeWithText("Health").assertExists()
        rule.onNodeWithText("To coordinator, Dictate & Send").assertExists()
        rule.onNodeWithText("Hold automatic messages for 15 minutes").assertExists()
        rule.onNodeWithText("Close").performClick()
        rule.runOnIdle { assertEquals(false, openHelp) }
    }
}
