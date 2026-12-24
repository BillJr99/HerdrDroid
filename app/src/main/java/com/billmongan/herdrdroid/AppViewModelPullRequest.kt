package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.ssh.ExecResult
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
