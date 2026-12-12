package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.redactCommandText
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
 * Posts one proposal as JSON to the configured endpoint. The endpoint
 * contract is owned by the policy helper (card perms-agent-level-allow-1211);
 * until it lands, the URL setting defaults to empty and the action is
 * hidden. Only pattern, scope, agent, pane label and a redacted sample
 * leave the phone; the bearer token is sent as an Authorization header
 * and is never logged.
 */
class HttpPolicyProposer(
    private val url: String,
    private val tokenProvider: () -> String,
) : PolicyProposer {
    override fun hidden(): Boolean = url.isBlank()

    override suspend fun propose(p: PolicyProposal): Result<Unit> = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext Result.failure(IllegalStateException("no policy endpoint configured"))
        try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5_000
                readTimeout = 5_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                val token = tokenProvider()
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            val body = JSONObject()
                .put("pattern", p.pattern)
                .put("scope", p.scope.wire)
                .put("agent", p.agent)
                .put("paneLabel", p.paneLabel)
                .put("sample", p.sample)
                .toString()
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            conn.disconnect()
            if (code in 200..299) Result.success(Unit)
            else Result.failure(IllegalStateException("policy endpoint answered $code"))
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
