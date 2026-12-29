package com.billmongan.herdrdroid.hermes

import org.json.JSONArray
import org.json.JSONObject

internal enum class HermesNativePromptKind { APPROVAL, CLARIFY }

internal enum class HermesNativePromptStatus {
    SENDING, ANSWERED, ANSWERED_ELSEWHERE, NOT_CONFIRMED, REFUSED,
}

internal data class HermesNativePromptTarget(
    val sessionId: String,
    val promptId: String,
    val executionGeneration: Long,
    val selection: Int,
    val connection: Any,
    val attachmentProof: Any,
)

internal data class HermesNativePrompt(
    val target: HermesNativePromptTarget,
    val kind: HermesNativePromptKind,
    val title: String,
    val command: String?,
    val description: String?,
    val choices: List<String>,
    val multiSelect: Boolean,
    val hiddenChoices: Set<String> = emptySet(),
)

internal fun parseHermesNativePrompt(
    data: JSONObject,
    kind: HermesNativePromptKind,
    target: HermesNativePromptTarget,
): HermesNativePrompt? {
    val advertised = data.optJSONArray("choices") ?: return null
    val choices = (0 until advertised.length()).map { i ->
        (advertised.opt(i) as? String)?.takeIf(String::isNotBlank) ?: return null
    }
    val description = (data.opt("description") as? String)?.takeIf(String::isNotBlank)
    if (kind == HermesNativePromptKind.CLARIFY) {
        val question = (data.opt("question") as? String)?.takeIf(String::isNotBlank) ?: return null
        val safeChoices = choices.filter(::hermesClarifyLabelIsUnchanged)
        val hidden = (choices - safeChoices.toSet()).map(String::trim).toSet()
        val note = if (hidden.isEmpty()) null else "Use the original conversation to pick a choice with text hidden by Hermes."
        return HermesNativePrompt(target, kind, question, null, note, safeChoices, data.opt("multi_select") == true, hidden)
    }
    val command = visibleHermesCommand(data)
    val actions = APPROVAL_CHOICES.filter { it in choices && (it == "deny" || command != null) }
    return HermesNativePrompt(target, kind, "Permission required", command, description, actions, false)
}

internal val HERMES_BROAD_APPROVAL_CHOICES = setOf("session", "always")
private val APPROVAL_CHOICES = listOf("once", "session", "always", "deny")

internal const val MAX_PENDING_NATIVE_FRAMES = 128

internal fun String.nativePromptKind(): HermesNativePromptKind? = when (this) {
    "approval" -> HermesNativePromptKind.APPROVAL
    "clarify" -> HermesNativePromptKind.CLARIFY
    else -> null
}

internal fun JSONObject.nativeNonnegativeLong(name: String): Long? =
    when (val value = opt(name)) {
        is Long -> value
        is Int -> value.toLong()
        else -> null
    }?.takeIf { it >= 0 }

// The gateway's labels are display text. These shapes can be substitutions rather than real labels.
// Hermes writes hidden code points with Python's unicode_escape: \xhh, \uhhhh and \Uhhhhhhhh, and of
// the single-letter escapes only \r (tab and newline pass through; BEL, BS, VT and FF become \x07,
// \x08, \x0b and \x0c; \N is never written). Other single letters are ordinary path text (C:\Users).
private val HERMES_PROJECTED_LABEL_MARKER = Regex(
    """«|»|\.\.\.|…|(?i:\[REDACTED)|\*{3}|⟨|⟩|\\(?:x[0-9A-Fa-f]{2}|u[0-9A-Fa-f]{4}|U[0-9A-Fa-f]{8}|r)|[\p{C}\p{Zl}\p{Zp}]""",
)

internal fun visibleHermesCommand(data: JSONObject): String? {
    // The native gateway projects the full command with sensitive values redacted.
    // An edit or explicitly clipped command needs its original approval surface.
    return (data.opt("command") as? String)?.takeIf {
        it.isNotBlank() && data.opt("truncated") != true && data.opt("command_truncated") != true &&
            !it.trimEnd().endsWith("…") && !it.trimEnd().endsWith("...") && !data.has("edit")
    }
}

internal fun hermesClarifyLabelIsUnchanged(text: String): Boolean =
    !HERMES_PROJECTED_LABEL_MARKER.containsMatchIn(text)

/** A typed answer is one element even when the user's text itself looks like a JSON array. */
internal fun encodeHermesClarification(multiSelect: Boolean, answers: List<String>): String = when {
    answers.isEmpty() -> ""
    multiSelect -> JSONArray(answers).toString()
    else -> answers.single()
}

internal fun HermesNativePrompt.canSendClarification(text: String): Boolean {
    if (text.trim() in hiddenChoices) return false
    if (hiddenChoices.isEmpty() || !multiSelect || !text.trimStart().startsWith('[')) return true
    val array = runCatching { JSONArray(text) }.getOrNull() ?: return true
    return (0 until array.length()).none { (array.opt(it) as? String)?.trim()?.let(hiddenChoices::contains) == true }
}
