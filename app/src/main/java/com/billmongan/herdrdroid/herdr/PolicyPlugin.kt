package com.billmongan.herdrdroid.herdr

import org.json.JSONObject

/**
 * Parses `herdr plugin list --json` using the same `result.plugins[].plugin_id` + `enabled`
 * shape pinned by `BoardEndpoint.kt` and `BoardSetup.kt`.
 */
internal fun parsePolicyPluginInstalled(json: String): Boolean {
    val plugins = runCatching { JSONObject(json).getJSONObject("result").getJSONArray("plugins") }.getOrNull() ?: return false
    return (0 until plugins.length()).any {
        plugins.getJSONObject(it).let { pl -> pl.optString("plugin_id") == "herdrdroid.policy" && pl.optBoolean("enabled") }
    }
}

/** hd2217-always-allow: herdrdroid.policy installed and enabled on this server. */
internal suspend fun Herdr.policyPluginInstalled(connection: Any): Boolean {
    if (backend == Backend.CORE) return false
    val command = cmd("plugin", "list", "--json")
    val result = commands?.immediate(command, 10, connection) ?: ssh.execNow(command, 10, connection)
    if (result.exit != 0) return false
    return parsePolicyPluginInstalled(result.out)
}

/**
 * Parses stdout from `plugin action invoke propose`. The server helper exits non-zero (e.g. 2)
 * with a JSON refusal (`{"ok": false, "error": "..."}`) on stdout; return that JSON body so the
 * caller surfaces the refusal reason instead of a generic transport failure.
 */
internal fun parsePolicyProposeOutput(exit: Int, stdout: String): String {
    val trimmed = stdout.trim()
    if (trimmed.startsWith("{") && runCatching { JSONObject(trimmed).has("ok") }.getOrDefault(false)) {
        return trimmed
    }
    if (exit != 0) throw HerdrError("The policy proposal could not be sent.", exit)
    return trimmed
}

/** Run the herdrdroid.policy propose action with the JSON proposal on stdin. */
internal suspend fun Herdr.policyPropose(connection: Any, json: ByteArray): String {
    check(backend != Backend.CORE)
    val command = cmd("plugin", "action", "invoke", "propose", "--plugin", "herdrdroid.policy")
    val result = commands?.input(command, json, connection) ?: ssh.execInputNow(command, json, 30, connection)
    return parsePolicyProposeOutput(result.exit, result.out)
}
