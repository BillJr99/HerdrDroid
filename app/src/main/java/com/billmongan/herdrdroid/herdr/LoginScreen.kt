package com.billmongan.herdrdroid.herdr

/**
 * 2.2.13: a harness's sign-in or connect flow on a pane's screen. The card offers the link, shows a
 * device code, takes a pasted-back code, or sends the harness's own login command or cancel key.
 */
internal enum class LoginFlow {
    /** The website gives a code that is pasted into the terminal (Claude, Pi, Oh My Pi, Hermes). */
    PASTE_BACK,
    /** The terminal shows a code that is typed into the website (Codex, Grok, Copilot, Muse, OpenCode, Kiro). */
    DEVICE_CODE,
    /** A sign-in link and nothing to type (a browser flow that ends on the computer). */
    LINK_ONLY,
    /** "Please run /login": no login screen yet, only a message and the command that starts one. */
    SIGNED_OUT,
    /**
     * Codex: "Your access token could not be refreshed ... Please sign in again." Codex's own /logout quits
     * Codex, so the recovery is to quit it and run `codex login --device-auth` in the pane's shell.
     */
    TOKEN_EXPIRED,
}

/**
 * The device code is a one-time credential: it is shown on the card and copied on request, and is
 * kept out of [toString], so a log line, a crash report or a notification built from this value
 * never carries it.
 */
internal class LoginPrompt(
    val harness: String,
    val flow: LoginFlow,
    val url: String?,
    val deviceCode: String?,
    val loginCommand: String?,
    /** The herdr key that cancels this screen, or null when none is verified (no Cancel button is shown). */
    val cancelKey: String?,
    /** TOKEN_EXPIRED only: the pane is already at a shell prompt, so the next step is the device sign-in. */
    val atShell: Boolean = false,
    val displayOnly: Boolean = false,
) {
    /**
     * A digest of the authorization link a paste-back or device screen shows. A replacement flow carries a new
     * link, so a card (or its remembered text) made for the old one can never be mistaken for the new one.
     */
    val authKey: String? = if (flow == LoginFlow.PASTE_BACK || flow == LoginFlow.DEVICE_CODE)
        url?.let { java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }
    else null

    /** True when the link itself carries the one-time device code (a `user_code` or `code` query value). */
    val linkIsSensitive: Boolean get() = url?.let { link ->
        val query = link.substringAfter('?', "").substringBefore('#')
        (deviceCode != null && link.contains(deviceCode)) ||
            query.split('&').any { it.substringBefore('=').lowercase() in SENSITIVE_QUERY_KEYS }
    } == true

    /** The link's host, shown beside the link so a look-alike address is easy to see. */
    val host: String? get() = url?.substringAfter("://")?.substringBefore('/')?.substringBefore('?')

    /**
     * Two prompts are the same step when the harness, flow, device code, authorization link (by digest, paste-back
     * and device screens), cancel key, display-only state and shell state agree. A second paste-back prompt with a new link is a
     * different step: the card for the first can no longer send.
     */
    fun sameAs(other: LoginPrompt?) = other != null && displayOnly == other.displayOnly && harness == other.harness && flow == other.flow &&
        deviceCode == other.deviceCode && authKey == other.authKey && cancelKey == other.cancelKey && atShell == other.atShell

    override fun toString() = "LoginPrompt(harness=$harness, flow=$flow)"
}

private class LoginSpec(
    val anchor: Regex,
    /** The cancel key when the screen came from the harness's own app, or null when unverified (no Cancel shown). */
    val appCancelKey: String?,
    val loginCommand: String? = null,
    /** True when a link alone, with neither a code nor a paste prompt, is a flow worth a card. */
    val linkOnly: Boolean = false,
    /** The cancel key when the screen came from the standalone `<harness> login ...` command run in a shell. */
    val shellCancelKey: String? = appCancelKey,
    /** Rows that show the screen is the standalone login command's own (besides its launcher row). */
    val standaloneEvidence: Regex? = null,
    /** Rows that show the screen is the harness app's own sign-in screen. */
    val appEvidence: Regex? = null,
    /** When set, the sign-in link's host must match: ordinary instructions that link elsewhere are not a sign-in. */
    val linkHost: Regex? = null,
)

private val LOGIN_SPECS: Map<String, LoginSpec> = mapOf(
    "claude" to LoginSpec(Regex("""^Browser didn't open\? Use the URL below to sign in\b.*"""), "esc", "/login"),
    // Codex and Copilot: Esc in the app's own screens (installed strings), Ctrl+C for the standalone device command (probe).
    "codex" to LoginSpec(Regex("""^Follow these steps to sign in with ChatGPT using device code authorization.*|^1\. Open this link in your browser and sign in.*|^Finish signing in via your browser.*"""),
        "esc", linkOnly = true, shellCancelKey = "C-c",
        standaloneEvidence = Regex("""^Welcome to Codex\b.*|^Follow these steps to sign in with ChatGPT using device code authorization.*"""),
        appEvidence = Regex("""(?i)\bpress esc\b""")),
    // agy: synthetic screen, no verified cancel key, and only a Google sign-in link counts.
    "agy" to LoginSpec(Regex("""(?i)^(?:please )?(?:visit|open|go to) the following (?:URL|link)\b.*|^(?:sign in|log in|authenticate) (?:to|with) (?:Google|Antigravity)\b.*"""),
        null, linkHost = Regex("""(?i)^(?:[a-z0-9-]+\.)*(?:google\.com|googleapis\.com|antigravity\.google)$""")),
    "grok" to LoginSpec(Regex("""^To sign in, open this URL in your browser:?$"""), "C-c"),
    "copilot" to LoginSpec(Regex("""^To authenticate, visit https://\S+ and enter code \S+.*"""), "esc", shellCancelKey = "C-c"),
    // kiro: synthetic screen, cancel key unverified.
    "kiro" to LoginSpec(Regex("""^Confirm the following code in the browser$"""), null),
    "muse" to LoginSpec(Regex("""^Open this page to sign in:?$"""), "C-c"),
    "hermes" to LoginSpec(Regex("""^(?:Authorize Hermes with your .*|Open this link in your browser:?)$"""), "C-c"),
    "pi" to LoginSpec(Regex("""^Login to \S.*"""), "esc", "/login"),
    "omp" to LoginSpec(Regex("""^[╭─\s]*Login to \S.*"""), "esc", "/login"),
    "opencode" to LoginSpec(Regex("""^Login with \S.*"""), "esc", "/connect"),
)

/** Harnesses whose sign-in is a pasted API key only: no link or code to show. */
internal val LOGIN_OUT_OF_SCOPE = setOf("vibe")

private val SENSITIVE_QUERY_KEYS = setOf("user_code", "device_code", "usercode", "code")
/** A shell command row that started the standalone login: `$ codex login --device-auth`. */
private val SHELL_LOGIN_ROW = Regex("""^\S{0,60}[$%#>]\s+(?:\S+\s+)*?(codex|copilot|grok|muse|kiro-cli|hermes)\s+(?:auth\s+)?login\b.*""")
private val TOKEN_EXPIRED_ROW = Regex("""^■\s*Your access token could not be refreshed because you have since logged out or signed in to another account\. Please sign in again\.$""")
private val TOKEN_EXPIRED_START = Regex("""^■\s*Your access token could not""")
/** Rows that end a wrapped notice: a composer or reply marker, a shell prompt, a box edge. */
private val NOTICE_CHROME = Regex("""^[›•■╭╰─└┌]|^\S{0,60}[$%#]$""")
private const val MAX_NOTICE_WRAP_ROWS = 4
private val SHELL_PROMPT_ROW = Regex("""^\S.*[$%#]$|^[$%#]$""")
/** The link must come within this many rows of its anchor. */
private const val MAX_ANCHOR_TO_LINK_ROWS = 6
private const val MAX_AFTER_TOKEN_ROWS = 6
private val URL_START = Regex("""https://\S+""")
private val DEVICE_CODE = Regex("""\b[A-Z0-9]{4}-[A-Z0-9]{4,6}\b""")
private val CODE_LABEL = Regex("""(?i)(?:\bcode\b\s*[:：]?\s*|enter code\s+)([A-Z0-9]{4}-[A-Z0-9]{4,6})\s*$""")
private val PASTE_PROMPT = Regex("""(?i)paste (?:the )?(?:authorization )?code|paste code here|authorization code\s*(?:\(|:)|enter the authorization code""")
private val STALE = Regex("""(?i)\^C|login (?:was )?cancel+ed|did not return|failed to login|login (?:was )?successful|successfully logged in|has expired|code (?:has )?expired|login interrupted|authentication (?:complete|successful|failed)|signed in successfully""")
private val SIGNED_OUT_ROW = Regex("""·\s*Please run /login\s*$""")
private val TRANSCRIPT_GLYPH = Regex("""^[●⎿✻✽✢✳⏺∴]""")
private const val NEAR_BOTTOM_ROWS = 12
private const val MAX_URL = 4096
/** A paste prompt this far below its link, or farther, is a different part of the screen. */
private const val MAX_LINK_TO_KEY_ROWS = 14

private fun loginRow(row: String): String = row.trim().trim('│', '┃', '|').trim()

private fun loginHarness(agent: String?): String? {
    val name = agent?.lowercase()?.trim() ?: return null
    val harness = if (name == "opencode" || name.startsWith("opencode-")) "opencode" else name
    return harness.takeIf { it in LOGIN_SPECS }
}

/**
 * The first https link at or after [start]. A link the harness wrapped over several rows is joined
 * while the next row is one unbroken word (a terminal wrap or a boxed one), so a sentence after it
 * never becomes part of it.
 */
private fun linkFrom(rows: List<String>, start: Int): String? {
    for (i in start until minOf(rows.size, start + MAX_ANCHOR_TO_LINK_ROWS + 1)) {
        val match = URL_START.find(loginRow(rows[i])) ?: continue
        val sb = StringBuilder(match.value)
        for (next in rows.drop(i + 1)) {
            val part = loginRow(next)
            if (part.isEmpty() || part.any(Char::isWhitespace) || part.startsWith("http") || DEVICE_CODE.matches(part)) break
            sb.append(part)
            if (sb.length > MAX_URL) return null
        }
        return sb.toString().takeIf { it.length in 12..MAX_URL }
    }
    return null
}

/** The device code shown on the screen, as a pasted-in label or on a row of its own. */
private fun deviceCodeFrom(rows: List<String>, start: Int): String? {
    for (i in start until rows.size) {
        val row = loginRow(rows[i])
        if (row.contains("https://") && !row.contains(" ")) continue
        CODE_LABEL.find(row)?.let { return it.groupValues[1] }
        if (DEVICE_CODE.matches(row)) return row
        // A sentence with the code inside: "visit <link> and enter code ABCD-1234".
        if (row.contains("enter code", ignoreCase = true)) DEVICE_CODE.find(row.substringAfter("enter code"))?.let { return it.value }
    }
    return null
}

private val TEMP_LOGIN_SUFFIX = Regex("""-tmp\d+$""")
private val CODEX_DEVICE_ROW = Regex("""^https://auth\.openai\.com/codex/device/?$""")

/** Read-only fallback for busy panes, temporary harness names and a standalone Codex shell.
 * Never retain a code beyond the live screen or authorize input from inferred identity. */
internal fun loginForCard(agent: String?, screen: String, working: Boolean): LoginPrompt? {
    val direct = detectLogin(agent, screen)
    if (!working && direct != null) return direct
    val name = agent?.trim()?.lowercase()?.replace(TEMP_LOGIN_SUFFIX, "")
    val harness = when (name) {
        "antigravity" -> "agy"
        "kiro-cli" -> "kiro"
        null, "", "shell" -> "codex"
        else -> name
    }
    val shell = name.isNullOrEmpty() || name == "shell"
    val parsed = direct ?: detectLogin(harness, screen) ?: run {
        // The numbered instructions can wrap or scroll away before the device command finishes.
        if (harness != "codex") return null
        val rows = stripAnsi(screen).lines()
        val link = rows.indexOfLast { CODEX_DEVICE_ROW.matches(loginRow(it)) }
        if (link < 0 || rows.drop(link + 1).take(6).none { loginRow(it).contains("one-time code", ignoreCase = true) }) return null
        loginScreen("codex", LOGIN_SPECS.getValue("codex"), rows, link) ?: return null
    }
    val url = parsed.url ?: return null
    if (shell && (parsed.flow != LoginFlow.DEVICE_CODE || !CODEX_DEVICE_ROW.matches(url))) return null
    return LoginPrompt(parsed.harness, parsed.flow, url, parsed.deviceCode, null, null, displayOnly = true)
}

/**
 * The sign-in flow [agent]'s screen shows, or null. Claude's "Please run /login" message counts only
 * while nothing but the composer follows it, so a stale one scrolled up the screen is not offered.
 */
internal fun detectLogin(agent: String?, screen: String): LoginPrompt? {
    val harness = loginHarness(agent) ?: return null
    val spec = LOGIN_SPECS.getValue(harness)
    val all = stripAnsi(screen).replace(' ', ' ').lines().map(String::trimEnd)
    val visible = all.dropLastWhile(String::isBlank)
    if (visible.isEmpty()) return null
    val anchor = visible.indexOfLast { spec.anchor.matches(loginRow(it)) }
    if (anchor >= 0) loginScreen(harness, spec, visible, anchor)?.let { return it }
    if (harness == "codex") return tokenExpired(spec, visible)
    if (harness != "claude") return null
    val notice = visible.indexOfLast { SIGNED_OUT_ROW.containsMatchIn(it.trim()) }
    if (notice < 0 || visible.size - notice > 30) return null
    // Anything after the message other than the composer (a reply, a tool line, the login screen) means it is not current.
    if (visible.drop(notice + 1).any { TRANSCRIPT_GLYPH.containsMatchIn(it.trim()) || it.trim() == "Login" }) return null
    return LoginPrompt(harness, LoginFlow.SIGNED_OUT, null, null, spec.loginCommand, null)
}

/**
 * Codex's refresh failure. It counts only while it is the newest thing on screen: at most a few rows follow it
 * (Codex's composer, or a shell prompt once Codex has quit) and none is a new turn, a later reply, or the
 * device sign-in command, so a message scrolled up behind later work is ignored. The card's one command is
 * `/quit` while Codex still runs, then `codex login --device-auth` at the shell prompt.
 */
private fun tokenExpired(spec: LoginSpec, rows: List<String>): LoginPrompt? {
    val end = tokenExpiredEnd(rows)
    if (end < 0) return null
    val after = rows.drop(end + 1).map(String::trim).filter(String::isNotEmpty)
    if (after.size > MAX_AFTER_TOKEN_ROWS || after.any { SHELL_LOGIN_ROW.matches(it) || it.startsWith("•") || it.startsWith("■") }) return null
    val atShell = after.isNotEmpty() && SHELL_PROMPT_ROW.matches(after.last()) && !after.last().startsWith("›")
    val command = if (atShell) "codex login --device-auth" else "/quit"
    return LoginPrompt("codex", LoginFlow.TOKEN_EXPIRED, null, null, command, null, atShell)
}

/**
 * The row where the refresh-failure notice ends, or -1. The terminal may wrap the notice over several rows, so a
 * bounded run of continuation rows (at most [MAX_NOTICE_WRAP_ROWS] more, stopping at a blank row or chrome such as a
 * prompt, a bullet or a box edge) is joined before the whole sentence is matched.
 */
private fun tokenExpiredEnd(rows: List<String>): Int {
    for (start in rows.indices.reversed()) {
        if (!TOKEN_EXPIRED_START.containsMatchIn(loginRow(rows[start]))) continue
        val parts = mutableListOf(loginRow(rows[start]))
        for (extra in 0..MAX_NOTICE_WRAP_ROWS) {
            if (extra > 0) {
                val next = start + extra
                if (next >= rows.size) break
                val part = loginRow(rows[next])
                if (part.isEmpty() || NOTICE_CHROME.containsMatchIn(part)) break
                parts += part
            }
            if (TOKEN_EXPIRED_ROW.matches(parts.joinToString(" ")) || TOKEN_EXPIRED_ROW.matches(parts.joinToString(""))) return start + extra
        }
    }
    return -1
}

private fun loginScreen(harness: String, spec: LoginSpec, rows: List<String>, anchor: Int): LoginPrompt? {
    val url = linkFrom(rows, anchor) ?: return null
    val urlRow = (anchor until rows.size).first { URL_START.containsMatchIn(loginRow(rows[it])) }
    val code = deviceCodeFrom(rows, anchor)
    val pasteRow = (anchor until rows.size).lastOrNull { PASTE_PROMPT.containsMatchIn(loginRow(rows[it])) }
    val flow = when {
        code != null -> LoginFlow.DEVICE_CODE
        pasteRow != null -> LoginFlow.PASTE_BACK
        spec.linkOnly -> LoginFlow.LINK_ONLY
        else -> return null
    }
    val keyRow = when (flow) {
        LoginFlow.PASTE_BACK -> pasteRow!!
        LoginFlow.DEVICE_CODE -> (anchor until rows.size).last { r ->
            loginRow(rows[r]).let { it.contains(code!!) } }
        else -> urlRow
    }
    val after = rows.drop(keyRow + 1).filter(String::isNotBlank)
    if (after.size > NEAR_BOTTOM_ROWS || after.any { STALE.containsMatchIn(loginRow(it)) } ||
        STALE.containsMatchIn(loginRow(rows[keyRow])) || keyRow - urlRow > MAX_LINK_TO_KEY_ROWS) return null
    if (spec.linkHost != null && !spec.linkHost.matches(LoginPrompt(harness, flow, url, null, null, null).host.orEmpty())) return null
    val cancelKey = cancelKeyFor(harness, spec, rows, anchor)
    return LoginPrompt(harness, flow, url, code.takeIf { flow == LoginFlow.DEVICE_CODE },
        spec.loginCommand, cancelKey)
}

/**
 * The cancel key follows the screen. Where the app and the standalone command differ, the screen must show
 * affirmative evidence for one of them (this harness's own launcher row, the latest one above the prompt, or the command's own text, or the app's own text) anywhere
 * in the viewport. Evidence for neither, or for both, offers no Cancel rather than a guessed key.
 */
private fun cancelKeyFor(harness: String, spec: LoginSpec, rows: List<String>, anchor: Int): String? {
    if (spec.appCancelKey == spec.shellCancelKey) return spec.appCancelKey
    val trimmed = rows.map { loginRow(it) }
    // Launcher evidence is this harness's own launcher, and the most recent launcher row above this prompt.
    val lastLauncher = (0 until anchor.coerceAtMost(rows.size)).mapNotNull { SHELL_LOGIN_ROW.matchEntire(rows[it].trim())?.groupValues?.get(1) }.lastOrNull()
    val launcherCommand = if (harness == "kiro") "kiro-cli" else harness
    val standalone = lastLauncher == launcherCommand || spec.standaloneEvidence?.let { re -> trimmed.any { re.matches(it) } } == true
    val app = spec.appEvidence?.let { re -> trimmed.any { re.containsMatchIn(it) } } == true
    return when {
        standalone && !app -> spec.shellCancelKey
        app && !standalone -> spec.appCancelKey
        else -> null
    }
}

/** A pasted code the card may send: one unbroken printable token, so it can never carry a second command. */
internal fun loginCodeIsSendable(code: String): Boolean {
    val text = code.trim()
    return text.isNotEmpty() && text.length <= 2048 && text.none { it.isWhitespace() || it.isISOControl() }
}
