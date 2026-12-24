package com.billmongan.herdrdroid.herdr

import java.net.URI
import org.json.JSONObject

internal enum class CheckGroup { Failed, Running, Passed, Skipped }
internal data class PrCheck(val name: String, val url: String?, val group: CheckGroup)
internal data class PrComment(val date: String, val author: String, val body: String)

private fun JSONObject.text(key: String) = if (isNull(key)) "" else redactSecrets(optString(key))
private fun JSONObject.rows(key: String) = optJSONArray(key)?.let { a ->
    List(a.length()) { a.getJSONObject(it) }
}.orEmpty()

internal data class PullRequest(
    val repo: String, val number: Int, val title: String, val state: String, val draft: Boolean,
    val branch: String, val head: String, val base: String, val conflicts: Boolean?,
    val decision: String, val checks: List<PrCheck>, val comments: List<PrComment>, val mergeStateStatus: String,
) {
    val green get() = conflicts == false && checks.any { it.group == CheckGroup.Passed } &&
        checks.none { it.group == CheckGroup.Failed || it.group == CheckGroup.Running }

    // gh can turn --auto into an immediate merge even with failing optional checks.
    val autoProblem: String? get() = when {
        mergeStateStatus in listOf("BLOCKED", "BEHIND") -> null
        mergeStateStatus !in listOf("CLEAN", "HAS_HOOKS", "UNSTABLE") -> "GitHub is still working this out. Refresh."
        green -> null
        else -> "GitHub would merge now because no check is required here. Wait until the checks pass."
    }

    fun sameTarget(other: PullRequest) = repo == other.repo && number == other.number && head == other.head &&
        base == other.base && state == other.state && draft == other.draft

    companion object {
        const val VIEW = "gh pr view --json number,title,url,state,isDraft,mergeable,mergeStateStatus,headRefName,headRefOid,baseRefName,statusCheckRollup,reviewDecision,comments,reviews"

        fun parse(json: String): PullRequest = with(JSONObject(json)) {
            val number = getInt("number")
            val url = URI(getString("url"))
            val path = url.path.removeSuffix("/pull/$number")
            require(number > 0 && url.scheme == "https" && url.host != null &&
                path.matches(Regex("/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) && url.path == "$path/pull/$number")
            val checks = rows("statusCheckRollup").map { c ->
                val result = c.text("state").ifBlank { c.text("conclusion") }
                val group = when (result) {
                    "SUCCESS" -> CheckGroup.Passed
                    "SKIPPED", "NEUTRAL" -> CheckGroup.Skipped
                    "PENDING", "EXPECTED" -> CheckGroup.Running
                    "" -> if (c.text("status") in listOf("QUEUED","IN_PROGRESS","PENDING","WAITING","REQUESTED"))
                        CheckGroup.Running else CheckGroup.Failed
                    else -> CheckGroup.Failed
                }
                val link = c.text("detailsUrl").ifBlank { c.text("targetUrl") }
                PrCheck(c.text("name").ifBlank { c.text("context") }.ifBlank { "Unnamed check" },
                    link.takeIf { runCatching { URI(it).let { u -> u.scheme == "https" && u.host != null && u.userInfo == null } }.getOrDefault(false) }, group)
            }.sortedBy { it.group }
            val comments = (rows("comments") + rows("reviews")).map { c ->
                PrComment(c.text("createdAt").ifBlank { c.text("submittedAt") },
                    c.optJSONObject("author")?.text("login").orEmpty(), c.text("body"))
            }.filter { it.body.isNotBlank() }.sortedByDescending { it.date }.take(20)
            val conflicts = when {
                text("mergeStateStatus") == "DIRTY" || text("mergeable") == "CONFLICTING" -> true
                text("mergeable") == "MERGEABLE" -> false
                else -> null
            }
            PullRequest(url.host + path, number, text("title"), text("state"), optBoolean("isDraft", true),
                text("headRefName"), text("headRefOid"), text("baseRefName"), conflicts, text("reviewDecision"), checks, comments,
                text("mergeStateStatus"))
        }
    }
}

internal enum class MergeMethod(val field: String, val flag: String) {
    Merge("mergeCommitAllowed", "--merge"),
    Squash("squashMergeAllowed", "--squash"),
    Rebase("rebaseMergeAllowed", "--rebase"),
}

internal data class MergePlan(val pr: PullRequest, val auto: Boolean, val methods: List<MergeMethod>) {
    val label get() = if (auto) "Merge when green" else "Merge now"

    fun command(method: MergeMethod): String {
        require(pr.state == "OPEN" && !pr.draft && pr.head.matches(Regex("[0-9a-f]{40}")) && pr.base.isNotBlank())
        require(method in methods && (if (auto) pr.autoProblem == null else pr.green))
        val mode = if (auto) " --auto" else ""
        return "gh pr merge ${pr.number}$mode --match-head-commit ${pr.head} ${method.flag} --repo ${shq(pr.repo)}"
    }
}
