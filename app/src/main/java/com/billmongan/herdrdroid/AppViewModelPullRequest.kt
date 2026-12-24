package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.ssh.ExecResult
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keep the server, connection and pane that supplied the card together through confirmation. */
internal class PrTarget(val server: String, val pane: Pane, val client: Herdr, val connection: Any) {
    fun matches(vm: AppViewModel) = vm.current?.id == server && vm.serverLive(server) && !vm.locked &&
        vm.herdr === client && client.connectionIdentity === connection &&
        vm.pane(pane.id)?.let { it.sameCardOccupant(pane) && it.cwd == pane.cwd } == true

    suspend fun run(command: String, permit: WritePermit? = null): ExecResult {
        val line = "cd ${shq(pane.cwd)} && export GH_PROMPT_DISABLED=1 && $command"
        val fake = client.commands
        if (fake == null) return client.ssh.execNow(line, 45, connection, permit)
        permit.admit()
        return fake.immediate(line, 45, connection)
    }

    suspend fun read(command: String): String {
        val result = run(command)
        if (result.exit == 0) return result.out
        val why = redactSecrets(result.err.ifBlank { result.out }).trim()
        error(when {
            result.exit == 127 -> "GitHub CLI (gh) is missing on this server."
            result.exit == 4 || why.contains("gh auth login", true) -> "GitHub CLI is not signed in on this server."
            why.contains("no pull request", true) -> "No pull request for this branch."
            else -> why.ifBlank { "The server could not read the pull request." }
        })
    }
}

internal fun AppViewModel.prTarget(id: String): PrTarget? {
    val p = pane(id)?.takeIf { it.cwd.startsWith("/") } ?: return null
    val h = herdr ?: return null
    return PrTarget(current?.id ?: return null, p, h, h.connectionIdentity ?: return null).takeIf { it.matches(this) }
}

internal suspend fun PrTarget.pullRequest() = withContext(Dispatchers.IO) {
    PullRequest.parse(read(PullRequest.VIEW))
}

internal suspend fun PrTarget.options(pr: PullRequest): MergePlan = withContext(Dispatchers.IO) {
    val fields = MergeMethod.entries.joinToString(",") { it.field }
    val repo = JSONObject(read("gh repo view ${shq(pr.repo)} --json $fields"))
    val methods = MergeMethod.entries.filter { repo.optBoolean(it.field) }
    check(methods.isNotEmpty()) { "This repository offers no merge method." }
    // gh repo view lists methods but omits allow_auto_merge. Never infer false from a missing field.
    val auto = read("gh api --hostname ${shq(pr.repo.substringBefore('/'))} ${shq("repos/" + pr.repo.substringAfter('/'))} --jq .allow_auto_merge")
        .trim().toBooleanStrictOrNull() ?: error("Could not tell whether this repository allows auto-merge.")
    MergePlan(pr, auto, methods)
}

internal class PrMerges {
    data class Key(val server: String, val repo: String, val number: Int, val head: String)
    fun key(target: PrTarget, pr: PullRequest) = Key(target.server, pr.repo, pr.number, pr.head)
    val results = mutableStateMapOf<Key, String>()
}

internal fun AppViewModel.mergePull(target: PrTarget, plan: MergePlan, method: MergeMethod) {
    val key = prMerges.key(target, plan.pr)
    val results = prMerges.results
    if (key in results) return
    results[key] = "Checking the pull request again…"
    val permit = WritePermit { target.matches(this) }
    viewModelScope.launch {
        results[key] = try {
            check(target.matches(this@mergePull))
            val fresh = target.pullRequest()
            check(fresh == plan.pr && target.options(fresh) == plan && target.matches(this@mergePull))
            val r = target.run(plan.command(method), permit)
            if (r.exit == 0) "GitHub accepted the merge request."
            else redactSecrets(r.err.ifBlank { r.out }).ifBlank { "The server refused the merge." }
        } catch (e: Exception) {
            if (permit.submitted && !writeRefusedBeforeInput(e))
                "It may have merged or scheduled the merge. Check GitHub before trying again."
            else "Nothing sent. Check the server and refresh the pull request."
        }
    }
}
