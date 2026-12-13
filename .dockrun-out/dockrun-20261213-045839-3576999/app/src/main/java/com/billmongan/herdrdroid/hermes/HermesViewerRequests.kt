package com.billmongan.herdrdroid.hermes

import org.json.JSONObject

internal class HermesViewerRequests(val enabled: Boolean) {
    fun capabilities(): JSONObject? =
        if (enabled) JSONObject().put("server_requests", true) else null

    fun allowsFrame(frame: JSONObject, method: String): Boolean =
        enabled || !frame.has("id") || method.isEmpty()
}
