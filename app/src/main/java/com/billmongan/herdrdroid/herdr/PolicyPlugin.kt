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

/** Run the herdrdroid.policy propose action with the JSON proposal on stdin. */
internal suspend fun Herdr.policyPropose(connection: Any, json: ByteArray): String {
    check(backend != Backend.CORE)
    val command = cmd("plugin", "action", "invoke", "propose", "--plugin", "herdrdroid.policy")
    val result = commands?.input(command, json, connection) ?: ssh.execInputNow(command, json, 30, connection)
    if (result.exit != 0) throw HerdrError("The policy proposal could not be sent.", result.exit)
    return result.out.trim()
}
