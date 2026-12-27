package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.channels.Channel
import org.json.JSONObject

/*
 * "Run as me" (2.3.0; "Run in my shell" in the previews of 2.2.33). A command runs over the app's own SSH login, the same
 * one the Waiting on you list decides with: no agent, no pane, no typing. The server's own code tool checks the user's
 * one-time code in the step that starts the command. Nothing here pretends to be a terminal; a tool that still refuses says
 * so itself. Only the user's tap on a card, and then on its form, reaches this. It never decides an approval: see [shellRefusal].
 */

internal const val SHELL_APPROVAL = "Not run here: it names a tool that decides approvals. Answer on the request's queue card instead, or use Run."
internal const val SHELL_UNREADABLE = "Not run here: the app can't read everything this would run, so it can't tell that it approves nothing. Use Run, or answer on the queue card."

/** What decides or grants approvals: the queue's tool, its settings, the approve step of a policy proposal. One place. */
private val APPROVAL_NAMES = Regex("""(?i)ask[-_.]?queue|protected[-_](?:propose|proposals?|approve|apply|install)|pre[-_]?approv|""" +
    """(?:approval|grant)s?[-_](?:queue|store|tap|settings|config)|approvals\.py|\bplugin\b[^\n]*\bapprovals\b|/approvals(?:/|\b)|\btotp\b""")

/** Words and marks that hide what runs. */
private val HIDES = Regex("""\$'|\b(?:eval|source|base64|base32|basenc|xxd|uudecode|openssl)\b|`|alias\b|--(?:to-command|checkpoint-action)|""" +
    """(?:^|[\s;&|])(?:PATH|BASH_ENV|ENV|LD_[A-Z_]+|GIT_[A-Z_0-9]+|PAGER|EDITOR|VISUAL)\+?=|""" +
    // A setting for one Git command can name a program to run. "git switch -c" is not one.
    """\bgit(?:\s+(?:-C|--git-dir|--work-tree|--namespace)\s+(?:"[^"]*"|'[^']*'|(?:\\.|[^\s\\])+)|\s+-(?!c\b)\S+)*\s+["']?(?:-c\b|--config-env|--exec-path)""")
/** Programs that run a file, a text or their own arguments, none of which the app has read. */
private val RUNNERS = setOf(".", "sh", "bash", "zsh", "dash", "ksh", "fish", "ash", "csh", "tcsh", "perl", "ruby", "node", "deno",
    "bun", "php", "lua", "awk", "gawk", "mawk", "nawk", "env", "xargs", "find", "parallel", "make", "just", "npm", "npx", "pnpm",
    "yarn", "cargo", "go", "gradle", "java", "uv", "uvx", "pipx", "pip", "nohup", "setsid", "timeout", "nice", "ionice", "stdbuf",
    "flock", "watch", "sudo", "su", "doas", "command", "exec", "builtin", "coproc", "trap", "ssh", "docker", "podman", "at",
    "batch", "crontab", "systemd-run", "script", "expect", "screen", "tmux", "herdr", "busybox", "toybox", "strace", "ltrace", "gdb",
    "chroot", "unshare", "nsenter", "setpriv", "runuser", "pkexec", "bwrap", "firejail", "proot", "fakeroot", "unbuffer", "rlwrap",
    "chrt", "taskset", "numactl", "prlimit", "start-stop-daemon", "run-parts", "tclsh", "wish", "guile", "pwsh", "Rscript", "julia",
    "cmake", "ninja", "meson", "mvn", "ant", "rake", "bundle", "composer", "dotnet", "poetry", "tox", "hash", "enable")
private val KEYWORDS = setOf("if", "then", "else", "elif", "fi", "do", "done", "while", "until", "for", "case", "esac", "select", "!", "time")
private val ASSIGNMENT = Regex("""[A-Za-z_]\w*(?:\[[^]]*])?\+?=.*""")
private val VARIABLE = Regex("""\$\{[^}]*\}""")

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

/** The most bytes of a command, or of the script file it runs, that the form shows; a longer one can't be run from here. */
internal const val SHELL_FILE_MAX = 60_000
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
 * 2.3.0: one talk with the server's side of "Run as me" (assets/run_as_me.py, docs/run-as-me.md). The program and the
 * request, with the user's code in it, are its first two lines on standard input. They are in no command line and no log.
 */
internal class RunAsMe(program: ByteArray, request: JSONObject) {
    internal val typed = Channel<String>(Channel.UNLIMITED).apply {
        trySend(java.util.Base64.getEncoder().encodeToString(program))
        trySend(request.toString())
    }
    /** Starts the next command. The program starts none by itself, so after a lost link at most one is in doubt. */
    fun go() { typed.trySend("go") }
    fun stop() { typed.trySend("stop") }
}

/** One command for the program. For a [file], [content] is what the form showed, and exactly that runs; [file] only names it to the script. */
internal fun runAsMeStep(command: String, file: ShellFile?, content: String?): JSONObject =
    if (file == null || content == null) JSONObject().put("line", command)
    else JSONObject().put("line", "exec ${file.interpreter ?: shebang(content)} -c \"\$1\" ${file.path}${file.args}").put("script", content)

private const val LOADER = """import sys,base64;exec(compile(base64.b64decode(sys.stdin.buffer.readline()),"run_as_me.py","exec"))"""

/** Holds [run]'s talk on [connection] or not at all; [permit] is claimed right before anything is sent. [onEvent] gets each reply, on any thread. */
internal suspend fun Herdr.runAsMe(connection: Any, run: RunAsMe, permit: WritePermit, onEvent: (JSONObject) -> Unit): Int {
    val command = "sh -c " + shq("exec $PY -I -c '$LOADER'")
    val open = StringBuilder()
    fun take(text: String) {
        open.append(text)
        while (true) {
            val end = open.indexOf("\n").takeIf { it >= 0 } ?: return
            // A login that prints a greeting is not the program.
            runCatching { JSONObject(open.substring(0, end)) }.getOrNull()?.let(onEvent)
            open.delete(0, end + 1)
        }
    }
    commands?.let { permit.admit(); return it.terminal(command, connection, run.typed, ::take) }
    return ssh.execTerminal(command, connection, run.typed, pty = false, permit = permit, onText = ::take)
}

private fun shebang(content: String) = if (Regex("""^#![^\n]*[/ ]sh\b""").containsMatchIn(content)) "sh" else "bash"

/**
 * Why a script does not do the same from here as from its file, or null: its text goes to the shell as an argument, so
 * bash can't say which file it came from, and options on its first line are not read.
 */
internal fun scriptDiffers(file: ShellFile, content: String): String? = when {
    "BASH_SOURCE" in content -> "Not run here: ${file.path} asks bash where its file is, and it would get another answer here. Use Run."
    file.interpreter == null && content.startsWith("#!") && !PLAIN_SHEBANG.containsMatchIn(content) ->
        "Not run here: the first line of ${file.path} gives its shell options that would not count here. Use Run."
    else -> null
}
private val PLAIN_SHEBANG = Regex("""^#![ \t]*\S*/(?:env[ \t]+)?(?:ba)?sh[ \t]*\r?(?:\n|$)""")

/** A script run by its own path must be a shell script: the app can't run another interpreter's exactly as shown. */
internal fun shellScript(file: ShellFile, content: String) =
    file.interpreter != null || !content.startsWith("#!") || Regex("""^#![^\n]*[/ ](?:ba)?sh\b""").containsMatchIn(content)
