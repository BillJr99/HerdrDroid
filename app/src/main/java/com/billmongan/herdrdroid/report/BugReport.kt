package com.billmongan.herdrdroid.report

import org.json.JSONObject

internal object BugReport {
    fun scrub(text: String): String = text

    fun build(appVersion: String, serverLabel: String, paneId: String, content: String, at: Long): Report =
        Report("Bug report: $paneId", content)

    data class Report(val title: String, val body: String) {
        fun fields(): JSONObject = JSONObject().put("title", title).put("resume_notes", body)
    }
}
