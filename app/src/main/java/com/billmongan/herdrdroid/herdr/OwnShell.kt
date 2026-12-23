package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.ExecResult

/*
 * 2.2.33: "Run in my shell". A command that only the user's own login may run (an approval tool, say) is run over the
 * app's own SSH login, the same one the Waiting on you list decides with: no agent, no pane, no typing. Nothing here
 * changes the environment or pretends to be a terminal; a tool that still refuses says so itself. Only the user's tap on
 * a card, and then on its confirmation, reaches this.
 */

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
