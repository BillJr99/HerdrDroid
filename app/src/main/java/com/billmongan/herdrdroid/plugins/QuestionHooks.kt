package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.shq
import kotlinx.coroutines.CancellationException

internal const val QUESTION_HOOK_NOTICE = "The app backs up ~/.claude/settings.json if it exists, then adds a PreToolUse hook for AskUserQuestion. " +
    "Only Claude Code queues questions automatically. Other agents keep their usual dialogs. Permission prompts stay with the agent."

/** The editor never returns settings. Translate only its fixed result words, including on SSH errors. */
internal suspend fun Herdr.questionHook(action: String, connection: Any): String? {
    require(action in setOf("status", "on", "off"))
    val reply = try {
        val result = now("python3 -I -B -c " + shq(ShippedPlugins.questionHooks()) + " $action # question-hooks $action", connection)
        result.out.trim().takeIf { result.exit == 0 }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    val why = when (reply) {
        "ok", "already" -> return if (action == "status") "on. If /hooks still omits AskUserQuestion after a few seconds, restart Claude Code." else null
        "off" -> return "off"
        "invalid" -> "The settings file contains invalid JSON or an unexpected hook format."
        "unsafe" -> "The settings file or its folder is a link or is unsafe to edit."
        "changed" -> "The settings file changed during the check."
        "disabled" -> "Claude Code has hooks disabled."
        else -> "The app could not verify the hook."
    }
    val step = if (action == "off") "Remove only the Questions entry" else "Check the AskUserQuestion entry"
    return "$why $step under hooks → PreToolUse in ~/.claude/settings.json. See Question hooks in the Questions README."
}
