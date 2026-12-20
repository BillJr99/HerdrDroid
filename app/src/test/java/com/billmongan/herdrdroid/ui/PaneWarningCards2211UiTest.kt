package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.paneWarningCommand
import com.billmongan.herdrdroid.herdr.paneWarningGuidance
import com.billmongan.herdrdroid.herdr.visiblePaneWarnings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1000dp")
class PaneWarningCards2211UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun startupWarningDoesNotOfferTheOriginalTerminal() {
        rule.setContent {
            PaneWarningCards(AppViewModel.PaneWarningReview("pane",
                listOf(AppViewModel.PaneWarningDetail("Sample warning", false)), temporary = true),
                {}, {}, {}, {}, {}, {})
        }
        rule.onNodeWithText("Startup warnings from a temporary Codex pane", substring = true).assertExists()
        rule.onNodeWithText("Show in terminal").assertDoesNotExist()
        rule.onNodeWithText("Dismiss").assertExists()
    }

    @Test fun badgeOpensItsWarningAndDismissReducesTheCount() {
        val warning = "A diagnostic record could not be written."
        val details = mutableStateOf(emptyList<AppViewModel.PaneWarningDetail>())
        val count = mutableStateOf(1)
        val review = mutableStateOf(false)
        var copied = ""
        rule.setContent {
            Column {
                if (count.value > 0) PaneWarningBadge(count.value, onClick = {
                    details.value = listOf(AppViewModel.PaneWarningDetail(warning, canDiagnose = false))
                    review.value = true
                })
                if (review.value) PaneWarningCards(
                    AppViewModel.PaneWarningReview("pane", warnings = details.value),
                    onClose = {}, onTerminal = {}, onCopy = { copied = it },
                    onDismiss = { text ->
                        details.value = details.value.filterNot { it.text == text }
                        count.value = details.value.size
                    },
                    onDiagnose = {}, onRestart = {},
                )
            }
        }
        rule.onNodeWithText(warning).assertDoesNotExist()
        rule.onNodeWithContentDescription("1 warning").performClick()
        rule.onNodeWithText(warning).assertExists()
        rule.onNodeWithText("Show in terminal").assertExists()
        rule.onNodeWithText("Restart pane").assertDoesNotExist()
        rule.onNodeWithText("Run codex doctor").assertDoesNotExist()
        rule.onNodeWithText("Copy text").performClick()
        rule.runOnIdle { assertEquals(warning, copied) }
        rule.onNodeWithText("Dismiss").performClick()
        rule.onNodeWithContentDescription("1 warning").assertDoesNotExist()
        rule.onNodeWithText("No new warnings").assertExists()
    }

    @Test fun claudeTriangleShowsLoginAndHookActionsAndDismissesEachWarning() =
        exerciseVisibleWarnings("claude", "claude-warnings-captured-134.txt",
            actions = mapOf("Renew login" to "/login", "Review hooks" to "/hooks"), guidance = emptyMap())

    @Test fun claudeRetirementOffersChooseModelOnlyAfterOpeningWarnings() =
        exerciseVisibleWarnings("claude", "claude-model-retirement-60x21.txt",
            actions = mapOf("Choose model" to "/model"), guidance = emptyMap())

    @Test fun museTriangleShowsTheResetNoticeAndGuardedUsageAction() =
        exerciseVisibleWarnings("muse", "muse-usage-134.txt",
            actions = mapOf("Check usage" to "/usage"), guidance = emptyMap())

    @Test fun vibeTriangleShowsUsageAndOffersTerminalFallback() =
        exerciseVisibleWarnings("vibe", "vibe-startup-captured-134.txt", actions = emptyMap(), guidance = emptyMap())

    @Test fun hermesTriangleShowsUpdateGuidanceWithoutRunningAnInstall() =
        exerciseVisibleWarnings("hermes", "hermes-update-134.txt", actions = emptyMap(),
            guidance = mapOf("Review update" to "hermes update"))

    @Test fun openCodeTriangleShowsUpdateGuidanceWithoutRunningAnInstall() =
        exerciseVisibleWarnings("opencode", "opencode-update-reconstructed.txt", actions = emptyMap(),
            guidance = mapOf("Review update" to "/update"))

    @Test fun ompTriangleShowsNativeRetryGuidanceWithoutSendingAKey() =
        exerciseVisibleWarnings("omp", "omp-retry-reconstructed.txt", actions = emptyMap(),
            guidance = mapOf("Review retry" to "F5"))

    @Test fun ompCancelledAskOffersManualRetryOnly() =
        exerciseVisibleWarnings("omp", "omp-ask-cancelled-60x21.txt", actions = emptyMap(),
            guidance = mapOf("Review retry" to "F5"))

    private fun exerciseVisibleWarnings(
        agent: String, fixture: String, actions: Map<String, String>, guidance: Map<String, String>,
    ) {
        val viewport = checkNotNull(javaClass.getResource("/warnings-2212/$fixture")).readText()
        val observed = visiblePaneWarnings(agent, viewport)
        check(observed.isNotEmpty()) { "The fixture must show a warning." }
        val details = observed.map { text ->
            val guide = paneWarningGuidance(agent, text)
            AppViewModel.PaneWarningDetail(text, false, guide?.label, guide?.instruction,
                canSubmitAction = paneWarningCommand(agent, text) != null)
        }
        val shown = mutableStateOf(false)
        val undismissed = mutableStateOf(details)
        val sent = mutableListOf<String?>()
        val guided = mutableListOf<String>()
        var openedTerminal = 0
        rule.setContent {
            Column {
                if (undismissed.value.isNotEmpty()) PaneWarningBadge(undismissed.value.size, onClick = { shown.value = true })
                if (shown.value) PaneWarningCards(
                    AppViewModel.PaneWarningReview("pane", undismissed.value),
                    onClose = { shown.value = false }, onTerminal = { openedTerminal++ }, onCopy = {},
                    onDismiss = { text -> undismissed.value = undismissed.value.filterNot { it.text == text } },
                    onDiagnose = {}, onRestart = {}, onGuidance = { guided += it },
                    onAction = { sent += paneWarningCommand(agent, it) },
                )
            }
        }
        val badge = if (details.size == 1) "1 warning" else "${details.size} warnings"
        observed.forEach { rule.onNodeWithText(it).assertDoesNotExist() }
        rule.onNodeWithContentDescription(badge).performClick()
        observed.forEach { rule.onNodeWithText(it).assertExists() }
        rule.runOnIdle { assertEquals(emptyList<String?>(), sent) }
        actions.keys.forEach { rule.onNodeWithText(it).performScrollTo().performClick() }
        guidance.keys.forEach { rule.onNodeWithText(it).performScrollTo().performClick() }
        if (actions.size == observed.size) rule.onNodeWithText("Show in terminal").assertDoesNotExist()
        if (observed.size == 1 && actions.isEmpty()) rule.onNodeWithText("Show in terminal").performClick()
        rule.runOnIdle {
            assertEquals(actions.values.toList(), sent)
            assertEquals(guidance.size, guided.size)
            guidance.values.zip(guided).forEach { (token, actual) -> check(token in actual) }
            assertEquals(if (observed.size == 1 && actions.isEmpty()) 1 else 0, openedTerminal)
        }
        repeat(observed.size) { rule.onAllNodesWithText("Dismiss")[0].performScrollTo().performClick() }
        rule.onNodeWithContentDescription(badge).assertDoesNotExist()
        rule.onNodeWithText("No new warnings").assertExists()
    }

    @Test fun aKnownWarningRequiresASeparateRestartConfirmation() {
        val confirm = mutableStateOf(false)
        var restarts = 0
        rule.setContent {
            PaneWarningCards(
                AppViewModel.PaneWarningReview("pane", warnings = listOf(
                    AppViewModel.PaneWarningDetail("Couldn't save diagnostic logs to its local database.", canDiagnose = true),
                )),
                onClose = {}, onTerminal = {}, onCopy = {}, onDismiss = {},
                onDiagnose = {}, onRestart = { confirm.value = true },
            )
            if (confirm.value) {
                WarningRestartDialog(onConfirm = { restarts++; confirm.value = false }, onCancel = { confirm.value = false })
            }
        }
        rule.onNodeWithText("Run codex doctor").assertExists()
        rule.onNodeWithText("Restart pane").performClick()
        rule.runOnIdle { assertEquals(0, restarts) }
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle { assertEquals(0, restarts) }
        rule.onNodeWithText("Restart pane").performClick()
        rule.onNodeWithText("Continue in terminal").performClick()
        rule.runOnIdle { assertEquals(1, restarts) }
    }

    /** 2.2.20: Hide warnings is the header control, and a wait that gave up offers Try again. */
    @Test fun hideAndRetryControlsAreOffered() {
        var hidden = 0
        var retried = 0
        rule.setContent {
            PaneWarningCards(
                AppViewModel.PaneWarningReview("pane", retry = true,
                    issue = "The pane is still working. Tap Try again to read the warnings."),
                onClose = {}, onTerminal = {}, onCopy = {}, onDismiss = {},
                onDiagnose = {}, onRestart = {},
                onHide = { hidden++ }, onRetry = { retried++ },
            )
        }
        rule.onNodeWithText("Hide warnings").performClick()
        rule.onNodeWithText("Try again").performClick()
        rule.runOnIdle {
            assertEquals(1, hidden)
            assertEquals(1, retried)
        }
    }

    @Test fun codexWarningSummaryCardShowsCountAndOpensWarningsPanel() {
        var opened = 0
        var terminal = 0
        rule.setContent {
            PaneWarningSummaryCard(
                count = 1,
                onViewWarnings = { opened++ },
                onTerminal = { terminal++ },
            )
        }
        rule.onNodeWithText("Codex reported 1 warning.").assertExists()
        rule.onNodeWithText("View warnings").performClick()
        rule.onNodeWithText("Show in terminal").performClick()
        rule.runOnIdle {
            assertEquals(1, opened)
            assertEquals(1, terminal)
        }
    }
}
