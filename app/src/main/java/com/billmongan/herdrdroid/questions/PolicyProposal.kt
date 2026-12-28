package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.herdr.Pane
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
 * Herdr server API the app already uses. No URL or token settings: the
 * plugin runs the server's policy-proposal helper, which queues the
 * proposal for out-of-band approval. The action stays hidden until the
 * plugin is installed and enabled on the server. Only the contract
 * fields leave the phone.
 */
class PluginPolicyProposer(private val exec: PolicyExec) : PolicyProposer {
    @Volatile private var installedCached: Boolean? = null

    /** Hidden until [probe] confirms the herdrdroid.policy plugin is installed and enabled. */
    override fun hidden(): Boolean = installedCached != true

    /**
     * Caches only a positive probe so linking the plugin later takes effect on the next refresh
     * without waiting for a reconnect.
     */
    override suspend fun probe(): Boolean {
        if (installedCached == true) return true
        val ok = runCatching { exec.installed() }.getOrDefault(false)
        if (ok) installedCached = true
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

private val NAMED_HOME = Regex("""(?<!\S)~[A-Za-z_][\w.-]*(?=/|\s|$)""")
private val HOME_PATH = Regex("""(?:/home|/Users|/var/home)/[^/\s]+|/root""")
// A Windows user directory (C:\Users\name), left intact by HOME_PATH above.
private val WIN_USER_PATH = Regex("""(?i)\b[A-Za-z]:\\Users\\[^\\\s]+""")
// Mask a bare IPv4 address together with its optional port.
private val BARE_IPV4 = Regex("""(?<![\w.])(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?(?!\w)""")
// user:pass@host: the whole "user:pass@" goes, so neither the username nor the password survives.
private val USER_HOST = Regex("""[\w.-]+(:[^@\s]*)?@[\w.-]+""")

/** Strip home-dir paths to `~`, mask user:pass@host and bare IPs, then redact secret-shaped values. */
internal fun sanitizeForProposal(text: String): String {
    val homes = NAMED_HOME.replace(text, "~")
    val paths = HOME_PATH.replace(homes, "~")
    val win = WIN_USER_PATH.replace(paths, "~")
    val masked = USER_HOST.replace(win, "<user>@<host>")
    val ips = BARE_IPV4.replace(masked, "<ip>")
    return redactCommandText(ips).let { Redact.text(it) }
}

/**
 * The Herdr tab label used for policy grants and board card lookup (e.g. "claude", "omp", "pi-tmp5"),
 * never the UI display name ("Claude", "Oh My Pi", "pi · pi-tmp5").
 */
internal fun policyPaneLabel(pane: Pane): String =
    pane.tabLabel.trim().ifBlank { pane.agent.orEmpty().trim() }

/**
 * Build a proposal from an approval prompt, or null when the card carries
 * no command (no button). The pattern generalises the command: first two
 * shell words kept, the rest replaced by `*` (for example "git status -s"
 * gives "git status*"). The sample is the redacted command.
 */
fun proposalFor(prompt: Prompt, agent: String, paneLabel: String, card: String = ""): PolicyProposal? {
    // 2.2.20: Junie's and Freehand's cards also name files and folders there; only a command makes a rule.
    if ((prompt.junieDialog || prompt.freehandPicker) && prompt.question != com.billmongan.herdrdroid.herdr.JUNIE_RUN_TITLE) return null
    val raw = prompt.parts?.command?.trim().orEmpty()
    val command = raw.ifBlank { prompt.approvalIdentity?.trim().orEmpty() }
    if (command.isBlank()) return null
    val words = command.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return null
    val sample = sanitizeForProposal(command)
    val pattern = sanitizeForProposal(words.take(2).joinToString(" ")) + "*"
    return PolicyProposal(pattern = pattern, agent = agent, paneLabel = paneLabel, sample = sample, card = card.trim())
}
