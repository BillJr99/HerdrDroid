package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.redactCommandText
import org.json.JSONObject

/** hd2217-always-allow: a proposed "always allow" policy rule for one approval. */
data class PolicyProposal(
    val pattern: String,
    val agent: String,
    val paneLabel: String,
    val sample: String,
    val card: String = "",
)

/** The proposer seam: one typed proposal in, a result out. The app never writes policy itself. */
interface PolicyProposer {
    suspend fun propose(p: PolicyProposal): Result<Unit>
    /** True until a probe confirms the plugin is installed and enabled; the action stays hidden. */
    fun hidden(): Boolean = false
    /** Probes the server once and caches whether the policy plugin is installed and enabled. */
    suspend fun probe(): Boolean = !hidden()
}

/**
 * The plugin invocation seam: run one herdr command with stdin, return
 * stdout. Production goes through the connected server's Herdr client;
 * tests use a fake.
 */
interface PolicyExec {
    /** True when the herdrdroid.policy plugin is installed and enabled. */
    suspend fun installed(): Boolean
    /** Run one command with the given stdin bytes; returns stdout text. */
    suspend fun invoke(command: String, stdin: ByteArray): String
}

/**
 * Proposes via the `herdrdroid.policy` plugin action `propose` over the
 * Herdr server API the app already uses (endpoint contract:
 * outputs/hd2217/extras/always-allow-endpoint.md). No URL or token
 * settings: the plugin runs bill-policy-propose on the server, which
 * queues the proposal for Bill's Telegram approval. The action stays
 * hidden while the plugin is not installed, so it never appears before
 * Bill links the plugin. Only the contract fields leave the phone.
 */
class PluginPolicyProposer(private val exec: PolicyExec) : PolicyProposer {
    @Volatile private var installedCached: Boolean? = null

    /** Hidden until [probe] confirms the herdrdroid.policy plugin is installed and enabled. */
    override fun hidden(): Boolean = installedCached != true

    override suspend fun probe(): Boolean {
        installedCached?.let { return it }
        val ok = runCatching { exec.installed() }.getOrDefault(false)
        installedCached = ok
        return ok
    }

    override suspend fun propose(p: PolicyProposal): Result<Unit> {
        if (!probe()) return Result.failure(IllegalStateException("policy plugin not installed"))
        return try {
            val body = JSONObject().apply {
                if (p.card.isNotBlank()) put("card", p.card)
                put("pane", p.paneLabel)
                put("pattern", p.pattern)
                put("reason", "Always allow this")
                put("source", "herdrdroid")
            }.toString()
            val out = exec.invoke(
                "plugin action invoke propose --plugin herdrdroid.policy",
                body.toByteArray(Charsets.UTF_8),
            )
            val reply = JSONObject(out)
            if (reply.optBoolean("ok")) Result.success(Unit)
            else Result.failure(IllegalStateException(reply.optString("error", "proposal refused")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

private val HOME_PATH = Regex("""/home/[^/\s]+""")

/** Strip home-dir paths to `~`, then redact secret-shaped values. */
internal fun sanitizeForProposal(text: String): String =
    redactCommandText(HOME_PATH.replace(text, "~")).let { Redact.text(it) }

/**
 * Build a proposal from an approval prompt, or null when the card carries
 * no command (no button). The pattern generalises the command: first two
 * shell words kept, the rest replaced by `*` (for example "git status -s"
 * gives "git status*"). The sample is the redacted command.
 */
fun proposalFor(prompt: Prompt, agent: String, paneLabel: String, card: String = ""): PolicyProposal? {
    val raw = prompt.parts?.command?.trim().orEmpty()
    val command = raw.ifBlank { prompt.approvalIdentity?.trim().orEmpty() }
    if (command.isBlank()) return null
    val words = command.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return null
    val sample = sanitizeForProposal(command)
    val pattern = sanitizeForProposal(words.take(2).joinToString(" ")) + "*"
    return PolicyProposal(pattern = pattern, agent = agent, paneLabel = paneLabel, sample = sample, card = card.trim())
}
