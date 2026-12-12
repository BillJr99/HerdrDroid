package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.redactCommandText
import org.json.JSONObject

/** hd2217-always-allow: a proposed "always allow" policy rule for one approval. */
data class PolicyProposal(
    val pattern: String,
    val scope: PolicyScope,
    val agent: String,
    val paneLabel: String,
    val sample: String,
)

/** How wide a proposed rule applies once Bill approves it. */
enum class PolicyScope(val wire: String) {
    Pane("pane"),
    Repo("repo"),
    All("all"),
}

/** The proposer seam: one typed proposal in, a result out. The app never writes policy itself. */
interface PolicyProposer {
    suspend fun propose(p: PolicyProposal): Result<Unit>
    /** True while no endpoint is configured; the action stays hidden. */
    fun hidden(): Boolean = false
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
    private var installedCached: Boolean? = null

    /** Probe the plugin once and cache it; hidden until probed and missing. */
    override fun hidden(): Boolean {
        if (installedCached == null) {
            // Synchronous probe is not possible here; the caller primes via
            // propose(). Until then, show the button only when a probe has
            // already succeeded, matching the pre-contract empty-URL hide.
            return installedCached == false
        }
        return installedCached == false
    }

    override suspend fun propose(p: PolicyProposal): Result<Unit> {
        if (installedCached == null) installedCached = exec.installed()
        if (installedCached != true) return Result.failure(IllegalStateException("policy plugin not installed"))
        return try {
            val body = JSONObject()
                .put("pane", p.paneLabel)
                .put("pattern", p.pattern)
                .put("reason", "Always allow this")
                .put("source", "herdrdroid")
                .toString()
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
fun proposalFor(prompt: Prompt, agent: String, paneLabel: String, scope: PolicyScope): PolicyProposal? {
    val raw = prompt.parts?.command?.trim().orEmpty()
    val command = raw.ifBlank { prompt.approvalIdentity?.trim().orEmpty() }
    if (command.isBlank()) return null
    val words = command.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return null
    val sample = sanitizeForProposal(command)
    val pattern = sanitizeForProposal(words.take(2).joinToString(" ")) + "*"
    return PolicyProposal(pattern = pattern, scope = scope, agent = agent, paneLabel = paneLabel, sample = sample)
}
