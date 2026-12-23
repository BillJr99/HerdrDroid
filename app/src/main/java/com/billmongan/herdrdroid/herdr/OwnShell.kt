package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.ExecResult

/*
 * 2.2.33: "Run in my shell". A command that only the user's own login may run is run over the
 * app's own SSH login, the same one the Waiting on you list decides with: no agent, no pane, no typing. Nothing here
 * changes the environment or pretends to be a terminal; a tool that still refuses says so itself. Only the user's tap on
 * a card, and then on its confirmation, reaches this. It never decides an approval: see [shellRefusal].
 */

internal const val SHELL_APPROVAL = "Not run here: it names a tool that decides approvals. Answer on the request's queue card instead, or use Run."
internal const val SHELL_UNREADABLE = "Not run here: the app can't read everything this would run, so it can't tell that it approves nothing. Use Run, or answer on the queue card."

/** What decides or grants approvals: the queue's tool, its settings, the approve step of a policy proposal. One place. */
private val APPROVAL_NAMES = Regex("""(?i)ask[-_.]?queue|protected[-_](?:propose|proposals?|approve|apply|install)|pre[-_]?approv|""" +
    """(?:approval|grant)s?[-_](?:queue|store|tap|settings|config)|approvals\.py|\bplugin\b[^\n]*\bapprovals\b|/approvals(?:/|\b)|\btotp\b""")

/** Words and marks that hide what runs. */
private val HIDES = Regex("""\$'|\b(?:eval|source|base64|base32|basenc|xxd|uudecode|openssl)\b|`|alias\b|--(?:to-command|checkpoint-action)|""" +
    """(?:^|[\s;&|])(?:PATH|BASH_ENV|ENV|LD_[A-Z_]+)\+?=""")
/** Programs that run a file, a text or their own arguments, none of which the app has read. */
private val RUNNERS = setOf(".", "sh", "bash", "zsh", "dash", "ksh", "fish", "ash", "csh", "tcsh", "perl", "ruby", "node", "deno",
    "bun", "php", "lua", "awk", "gawk", "mawk", "nawk", "env", "xargs", "find", "parallel", "make", "just", "npm", "npx", "pnpm",
    "yarn", "cargo", "go", "gradle", "java", "uv", "uvx", "pipx", "pip", "nohup", "setsid", "timeout", "nice", "ionice", "stdbuf",
    "flock", "watch", "sudo", "su", "doas", "command", "exec", "builtin", "coproc", "trap", "ssh", "docker", "podman", "at",
    "batch", "crontab", "systemd-run", "script", "expect", "screen", "tmux", "herdr")
private val KEYWORDS = setOf("if", "then", "else", "elif", "fi", "do", "done", "while", "until", "for", "case", "esac", "select", "!", "time")
private val ASSIGNMENT = Regex("""[A-Za-z_]\w*(?:\[[^]]*])?\+?=.*""")
private val VARIABLE = Regex("""\$\{[^}]*}""")

/** [text] as the shell joins it: comment lines gone, a line that ends in a backslash one with the next. */
private fun logicalLines(text: String): List<String> {
    val out = mutableListOf<String>()
    var open = ""
    for (line in text.lines()) {
        // A comment line never goes on to the next one. One that could hold a substitution inside a quoted text is read.
        if (open.isEmpty() && line.trimStart().startsWith("#") && "$(" !in line && '`' !in line) continue
        if (line.takeLastWhile { it == '\\' }.length % 2 == 1) open += line.dropLast(1)
        else { out += open + line; open = "" }
    }
    if (open.isNotEmpty()) out += open
    return out
}

/** Whether the program that [command] (one simple command, quotes gone) starts is one whose work is not all in sight. */
private fun unread(command: String): Boolean {
    val word = command.trim().split(Regex("\\s+")).firstOrNull { it.isNotEmpty() && it !in KEYWORDS && !ASSIGNMENT.matches(it) } ?: return false
    if (word == "[" || word == "[[") return false
    if (word.any { it in "$*?[<>" }) return true
    if ('/' in word && !(word.startsWith("/usr/") || word.startsWith("/bin/") || word.startsWith("/sbin/"))) return true
    val name = word.substringAfterLast('/')
    return name in RUNNERS || name.startsWith("python")
}

/**
 * 2.2.33: why [text], a command or what a script holds, can't run over your own login, or null. An agent writes it, and
 * the queue's tool trusts that login, so this errs towards no: the normal Run is still there, where the tool asks for its code.
 */
internal fun shellRefusal(text: String): String? {
    val lines = logicalLines(text.replace("\r\n", "\n"))
    fun bare(s: String) = s.replace("\\\n", "").filterNot { it == '\'' || it == '"' || it == '\\' }
    if (APPROVAL_NAMES.containsMatchIn(bare(text)) || lines.any { APPROVAL_NAMES.containsMatchIn(bare(it)) }) return SHELL_APPROVAL
    val hidden = lines.any { line ->
        HIDES.containsMatchIn(line) || bare(VARIABLE.replace(line) { "\$V" }).let { plain ->
            HIDES.containsMatchIn(plain) || plain.split(';', '&', '|', '(', ')', '{', '}', '`').any(::unread)
        }
    }
    return if (hidden) SHELL_UNREADABLE else null
}

/** A script file a command runs, as far as the app can tell: its interpreter, its path and its plain arguments. */
internal data class ShellFile(val interpreter: String?, val path: String, val args: String)

private const val PLAIN = """[A-Za-z0-9_.,/=:@%+~-]+"""
/** "bash FILE", "sh FILE", "./FILE" or "path.sh", with plain arguments only, so that the words can go to a shell as they are. */
private val SHELL_FILE = Regex("""^(?:(bash|sh)[ \t]+)?((?![-=])$PLAIN)((?:[ \t]+$PLAIN)*)$""")

internal fun shellFile(command: String): ShellFile? {
    val (interpreter, path, args) = SHELL_FILE.matchEntire(command.trim())?.destructured ?: return null
    if (interpreter.isEmpty() && !(path.startsWith("./") || path.endsWith(".sh") && '/' in path)) return null
    return ShellFile(interpreter.ifEmpty { null }, path, args)
}

/** The most of a script file the confirmation shows; a longer one can't be run from here. */
internal const val SHELL_FILE_MAX = 60_000
private const val SHELL_SECONDS = 600L
private const val READ_SECONDS = 20L

private fun inFolder(folder: String) = "cd -- ${shq(folder)} || { echo 'The folder is gone.' >&2; exit 1; }\n"

/** The file's first [SHELL_FILE_MAX] bytes and one more, in base64, so that what comes back is what is there. */
private fun readCommand(folder: String, file: ShellFile) = "sh -c " + shq(
    inFolder(folder) + "f=${file.path}\n[ -f \"\$f\" ] && [ -r \"\$f\" ] || exit 3\nhead -c ${SHELL_FILE_MAX + 1} -- \"\$f\" | base64")

/** The file's bytes, or null when there is no file there to read. A broken link throws. */
internal suspend fun Herdr.readShellFile(connection: Any, folder: String, file: ShellFile): ByteArray? {
    val command = readCommand(folder, file)
    val r = commands?.immediate(command, READ_SECONDS, connection) ?: ssh.execNow(command, READ_SECONDS, connection)
    return if (r.exit != 0) null else runCatching { java.util.Base64.getMimeDecoder().decode(r.out) }.getOrNull()
}

/**
 * Runs [command] in [folder] in a login shell of the user's own. For a [file], [content] is what the confirmation showed,
 * and exactly that runs, whatever the file holds by now; [file] only names it to the script.
 */
internal suspend fun Herdr.runInOwnShell(connection: Any, folder: String, command: String, file: ShellFile?, content: String?,
                                         allowed: () -> Boolean): ExecResult {
    val line = if (file != null && content != null)
        "bash -lc " + shq(inFolder(folder) + "exec ${file.interpreter ?: shebang(content)} -c \"\$1\" ${file.path}${file.args}") + " - " + shq(content)
    else "bash -lc " + shq(inFolder(folder) + command)
    // Closed stdin: a command that asks a question gets no answer, and says so, instead of hanging.
    return commands?.input(line, ByteArray(0), connection)
        ?: ssh.execInputNow(line, ByteArray(0), SHELL_SECONDS, connection, WritePermit(allowed))
}

private fun shebang(content: String) = if (Regex("""^#![^\n]*[/ ]sh\b""").containsMatchIn(content)) "sh" else "bash"

/** A script run by its own path must be a shell script: the app can't run another interpreter's exactly as shown. */
internal fun shellScript(file: ShellFile, content: String) =
    file.interpreter != null || !content.startsWith("#!") || Regex("""^#![^\n]*[/ ](?:ba)?sh\b""").containsMatchIn(content)
