package com.billmongan.herdrdroid.diag

/**
 * Takes secrets out of text the app hands to the user to share (1.4.0, the debug bundle): API
 * keys and tokens in their usual shapes, private key blocks, JWTs, "password=..." style
 * assignments, web addresses (kept as their scheme only, as [DiagLog.hideUrl] does) and e-mail
 * addresses. What's left is the screen's shape, which is what a parser bug needs.
 */
object Redact {
    /** Keys and tokens known by their own prefix. 2.2.19: also read across a line break or a space by [RelaySecretScan]. */
    internal val TOKENS: List<Pair<Regex, String>> = listOf(
        Regex("""\b(?:sk|pk|rk)-[A-Za-z0-9_-]{16,}|\b(?:sk|pk|rk)_(?:live|test)_[A-Za-z0-9]{16,}""") to "[key redacted]",
        Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}|\bgithub_pat_[A-Za-z0-9_]{20,}|\b(?:glpat-|npm_|hf_)[A-Za-z0-9_-]{20,}""") to "[token redacted]",
        Regex("""\bA(?:KIA|SIA)[0-9A-Z]{16}|\bAIza[0-9A-Za-z_-]{35}""") to "[key redacted]",
        Regex("""\bxox[abprs]-[A-Za-z0-9-]{10,}|\b\d{8,10}:[A-Za-z0-9_-]{35}""") to "[token redacted]",
        Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}""") to "[token redacted]",
    )

    /** What is a secret in itself (2.2.19). Addresses and long hex or base64 runs (a git commit) below are not, on their own. */
    private val SECRETS: List<Pair<Regex, String>> = listOf(
        // A block cut off before its END line is still a key: the rest of the text goes with it.
        Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----(?:[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----|[\s\S]*)""") to "[private key redacted]",
        // 2.2.33: the one-time code in an approval queue's answer line.
        Regex("""(ask-queue\s+answer\s+)[0-9]{3}\s?[0-9]{3}\b""") to "$1[redacted]",
        // Before the keyword rule, so "Authorization: Bearer x" loses x, not just the word Bearer.
        Regex("""(?i)\bbearer\s+[A-Za-z0-9._~+/-]{12,}=*""") to "Bearer [redacted]",
        // A digit or "=" tells the value from prose ("a basic understanding").
        Regex("""(?i)\bbasic\s+(?=\S*[0-9=])[A-Za-z0-9+/]{12,}={0,2}""") to "Basic [redacted]",
        // A name and password in a web address.
        Regex("""(?<=://)[^/\s:@]+:[^/\s@]+@""") to "redacted@",
        // A keyword with ':' or '=' (not plain prose such as "the token here"), and first of the
        // value rules, so it never matches inside a placeholder another rule put in (from a review).
        Regex("""(?i)\b(password|passwd|passphrase|secret|token|api[_-]?key)(\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s\[]\S*)""") to "$1$2[redacted]",
    ) + TOKENS

    private val RULES: List<Pair<Regex, String>> = SECRETS + listOf(
        Regex("""\b(?:wss?|https?)://\S+""", RegexOption.IGNORE_CASE) to "",
        Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""") to "[e-mail redacted]",
        // A bare IPv4 address or host:port, which a server label or a message can hold (hd2217 review L1).
        Regex("""\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b""") to "[address redacted]",
        // A long unbroken run of base64 or hex, as a stray key or token would be.
        Regex("""\b[A-Za-z0-9+/]{40,}={0,2}""") to "[long value redacted]",
    )

    /** Whether [s] holds something [text] would take out as a secret. */
    fun holdsSecret(s: String): Boolean = SECRETS.any { it.first.containsMatchIn(s) }

    /** [s] without its secrets only, for a command you read before you run it ([com.billmongan.herdrdroid.herdr.BangCommands.shown]). */
    internal fun secrets(s: String): String = SECRETS.fold(s) { out, (re, with) -> re.replace(out, with) }

    fun text(s: String): String {
        var out = s
        for ((re, with) in RULES) {
            out = if (with.isEmpty()) re.replace(out) { m -> DiagLog.hideUrl(m.value) } else re.replace(out, with)
        }
        return out
    }
}
