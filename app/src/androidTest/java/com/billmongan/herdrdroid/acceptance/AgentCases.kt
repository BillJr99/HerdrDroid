package com.billmongan.herdrdroid.acceptance

/** One recorded question or approval: its screen, the agent's menu on it, and the rows the tests tap. */
internal class Dialog(val asset: String, private val rows: List<String>, private val focus: Int = 0,
                      private val letters: Map<String, String> = emptyMap(), private val numbers: Boolean = false,
                      val pick: String, val deny: String = "",
                      /** The app asks a second time before it sends [pick], because it lasts. */ val asks: Boolean = false) {
    fun menu() = Menu(rows, focus, letters, numbers)
}

/** One agent kind with its recorded screens. [question] or [approval] is null where the agent has no such dialog recorded. */
internal class AgentCase(val agent: String, val question: Dialog?, val approval: Dialog?,
                         val idle: String = "$agent/sim/idle.ansi", val working: String = "$agent/sim/working.ansi")

private val PETS = listOf("Cat", "Dog", "Fox", "Other")
private val COLORS = listOf("Red", "Green", "Blue", "Other")

/**
 * Every agent kind the app chats with. The rows are read off the recorded screens, not from the app's parser.
 * Freehand never asks for approval (it has no sandbox to leave); no question with answer rows is recorded for
 * Kiro or Muse, which ask in plain text. Oh My Pi and OpenCode have no working recording, so a working pane shows
 * their input box with Herdr's "working" status.
 */
internal val AGENT_CASES = listOf(
    AgentCase("agy",
        Dialog("agy/sim/question.ansi", COLORS, pick = "Green"),
        Dialog("agy/sim/approval.ansi", listOf("Yes, allow access", "Yes, and always allow", "No, deny access"), numbers = true,
            pick = "Yes, allow access", deny = "No, deny access")),
    AgentCase("claude",
        Dialog("claude-2214-composer/question.txt", COLORS, pick = "Green"),
        Dialog("claude/sim/approval.ansi", listOf("Yes", "Yes, and switch", "No"), pick = "Yes", deny = "No"),
        working = "claude/working.ansi"),
    AgentCase("codex",
        Dialog("codex/sim/question.ansi", PETS, pick = "Dog"),
        Dialog("codex/sim/approval.ansi", listOf("Yes, proceed", "Yes, and don't ask", "No, and tell Codex"),
            letters = mapOf("y" to "Yes, proceed", "p" to "Yes, and don't ask", "esc" to "No, and tell Codex"),
            pick = "Yes, proceed", deny = "No, and tell Codex")),
    AgentCase("copilot",
        Dialog("copilot/sim/question.ansi", PETS, pick = "Dog"),
        Dialog("copilot/sim/approval.ansi", listOf("Yes", "No"), letters = mapOf("esc" to "No"), pick = "Yes", deny = "No")),
    AgentCase("freehand",
        Dialog("freehand/sim/question.ansi", listOf("Yes, I trust this folder", "No"), pick = "Yes, I trust this folder", asks = true),
        null),
    AgentCase("grok",
        Dialog("grok/sim/question.ansi", COLORS, numbers = true, pick = "Green"),
        Dialog("grok/sim/approval.ansi", listOf("Always allow: curl", "Yes, proceed", "No, reject", "Never allow: curl", "Yes, and don't ask"),
            focus = 1, pick = "Yes, proceed", deny = "No, reject")),
    AgentCase("hermes",
        Dialog("hermes/sim/sim-question.ansi", COLORS, pick = "Blue"),
        Dialog("hermes/sim/sim-approval.ansi", listOf("Allow once", "Allow for this session", "Add to permanent allowlist", "Deny"),
            pick = "Allow once", deny = "Deny"),
        idle = "hermes/sim/sim-idle.ansi", working = "hermes/sim/sim-working.ansi"),
    AgentCase("junie",
        Dialog("junie/sim/question.ansi", COLORS, pick = "Green"),
        Dialog("junie/sim/approval.ansi", listOf("Allow once", "Always allow", "Deny", "Or reject with a reason"),
            pick = "Allow once", deny = "Deny")),
    AgentCase("kiro", null,
        Dialog("kiro/sim/approval.ansi", listOf("Yes, single permission", "Trust, always allow", "No"),
            pick = "Yes, single permission", deny = "No")),
    AgentCase("muse", null,
        Dialog("muse/sim/approval.ansi", listOf("Allow this stage once", "Always allow", "Abort the entire command"),
            letters = mapOf("y" to "Allow this stage once", "p" to "Always allow", "esc" to "Abort the entire command"),
            pick = "Allow this stage once", deny = "Abort the entire command")),
    AgentCase("omp",
        Dialog("omp/captured-19.3-ask/radio.txt", listOf("Blue", "Green", "Other", "Submit"), focus = 1, pick = "Blue"),
        Dialog("omp/sim/approval.ansi", listOf("Approve", "Approve bash for this session", "Deny"), pick = "Approve", deny = "Deny"),
        working = "omp/sim/idle.ansi"),
    AgentCase("opencode",
        Dialog("opencode/sim/question.ansi", listOf("Single column", "Two columns", "Stacked cards"), numbers = true, pick = "Two columns"),
        Dialog("opencode/sim/permission.ansi", listOf("Allow once", "Always allow", "Reject"), letters = mapOf("esc" to "Reject"),
            pick = "Allow once", deny = "Reject"),
        working = "opencode/sim/idle.ansi"),
    AgentCase("pi",
        Dialog("pi/sim/question.ansi", listOf("Summarize the branch", "Keep it as is", "Cancel the switch"), focus = 1, pick = "Cancel the switch"),
        Dialog("pi/sim/approval.ansi", listOf("Yes", "No"), pick = "Yes", deny = "No")),
    AgentCase("vibe",
        Dialog("vibe/sim/question.ansi", PETS, pick = "Dog"),
        Dialog("vibe/sim/approval.ansi", listOf("Allow once", "Allow for remainder", "Always allow", "Deny"), letters = mapOf("esc" to "Deny"),
            pick = "Allow once", deny = "Deny")),
)
