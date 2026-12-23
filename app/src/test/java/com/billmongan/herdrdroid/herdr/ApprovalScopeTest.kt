package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalScopeTest {
    @Test fun classifyEveryCapturedApproval() = runBlocking {
        val covered = mutableSetOf<String>()
        val unknown = sortedSetOf<String>()
        val errors = mutableListOf<String>()
        for (source in CardMatrix2215.sources()) {
            val card = CardMatrix2215.card(source) ?: continue
            if (CardMatrix2215.kind(card) != "approval") continue
            for (row in card.choices) {
                val scope = row.approvalScope()
                val label = row.label
                val expected = when {
                    approvesFromNowOn(row) || label.startsWith("Never allow:") || label.startsWith("Create deny rule") ||
                        label.contains("block this host in the future") || label.contains("for this turn") ||
                        label.contains("use auto mode") || label.contains("Autopilot execution mode") -> ApprovalScope.STANDING
                    // Plan controls and question options are not one-time tool permissions.
                    label.startsWith("Approve and ") || label.startsWith("Yes - ") || label.startsWith("No - ") ||
                        label in listOf("Yes, enter plan mode", "Yes, manually approve edits", "Yes, implement this plan",
                            "No, start implementing now", "Exit to Interactive execution mode without running the plan") -> ApprovalScope.UNKNOWN
                    label.startsWith("Abort the entire command") || isRefusalLabel(label) ||
                        label.startsWith("Do not trust") || label == "Keep untrusted" -> ApprovalScope.REFUSAL
                    CardMatrix2215.role(card, row) == "approve-once" -> ApprovalScope.ONCE
                    else -> ApprovalScope.UNKNOWN
                }
                if (scope == ApprovalScope.UNKNOWN) unknown += "${source.agent} $label"
                if (scope != expected) errors += "${source.id} $label expected $expected got $scope"
                if (scope == ApprovalScope.REFUSAL || scope == ApprovalScope.ONCE) covered += source.agent
            }
        }
        unknown.forEach { println("Unknown approval choice: $it") }
        assertTrue(errors.joinToString("\n"), errors.isEmpty())
        for (agent in listOf("agy", "claude", "codex", "copilot", "freehand", "grok", "hermes", "junie",
                "kiro", "muse", "omp", "opencode", "pi", "vibe")) assertTrue(agent, agent in covered)
    }

    @Test fun unfamiliarAffirmativesNeverBecomeOneTimeApprovals() {
        for (label in listOf("Yes, proceed with other requests", "Allow everything today", "Approve only similar changes"))
            assertEquals(ApprovalScope.UNKNOWN, Choice(label, "1", false).approvalScope())
        for (label in listOf("No, don't ask again", "Deny forever", "Reject and create a deny rule"))
            assertEquals(ApprovalScope.STANDING, Choice(label, "2", false).approvalScope())
        assertEquals(ApprovalScope.STANDING, Choice("Yes", "1", false, description = "Always allow").approvalScope())
    }
}
