package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * 2.3.0: one idle Oh My Pi pane on this machine: a small `herdr` program that keeps the box in files, so the app's real
 * commands, the checks on the computer included, run against a box that behaves as Oh My Pi's. An empty box shows
 * [suggest] in the suggestion colour; typed text takes its place. All text is invented.
 * Files that make it misbehave: `swap` (another terminal is in the pane from that read on), `list` (a completion list
 * under the box while the probe's letter is in it), `send` ("lost": the letter goes in and the command still fails,
 * "refused": it fails and nothing goes in), `stuck` (Backspace fails).
 */
internal class OmpBoxRig(suggest: String = SUGGESTION, typed: String = "", grey: Boolean = false) : Herdr.Commands, AutoCloseable {
    private val dir = kotlin.io.path.createTempDirectory("omp-box").toFile()
    val path: String = File(dir, "herdr").path
    override var connection: Any? = Any()
    val client = Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), path, Backend.TUI, null, this)
    val commands: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    init {
        File(path).writeText(PROGRAM)
        check(File(path).setExecutable(true))
        set("suggest", suggest); set("typed", typed); set("status", "idle")
        if (grey) set("grey", "1")
    }

    private fun get(name: String) = File(dir, name).takeIf { it.exists() }?.readText().orEmpty()
    fun set(name: String, value: String) = File(dir, name).writeText(value)

    /** What is typed in the box now. */
    val typed get() = get("typed")
    /** What the agent was sent, with whatever stood in the box before it. */
    val submitted get() = get("submitted").lines().filter { it.isNotEmpty() }
    /** Every text and key that reached the pane, in order. */
    val writes get() = get("writes").lines().filter { it.isNotEmpty() }
    val probes get() = commands.count { "signal.SIGHUP" in it }

    fun screen(): String = sh("$path pane read w1:p1").out
    fun pane(): Pane = runBlocking { client.cardPaneGuarded("w1:p1", connection!!)!!.first }

    private fun sh(command: String): ExecResult {
        val run = ProcessBuilder("sh", "-c", command).start()
        run.outputStream.close()
        val out = run.inputStream.readBytes().toString(Charsets.UTF_8)
        val err = run.errorStream.readBytes().toString(Charsets.UTF_8)
        return ExecResult(run.waitFor(), out, err)
    }

    override suspend fun bulk(command: String) = ExecResult(0,
        "{\"result\":{\"panes\":[" + org.json.JSONObject(sh("$path pane get w1:p1").out).getJSONObject("result").getJSONObject("pane") +
            "]}}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[]}}", "")
    override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
        commands += command
        return if ("'plugin' 'list'" in command) ExecResult(0, """{"result":{"plugins":[]}}""", "") else sh(command)
    }
    /** The relay's question about background work: none. */
    override suspend fun input(command: String, input: ByteArray, expectedConnection: Any) =
        ExecResult(0, """{"ok":true,"busy":{"w1:p1":0}}""", "")

    override fun close() { dir.deleteRecursively() }

    companion object {
        const val SUGGESTION = "Run the sample checks again and fix the first one"

        private val PROGRAM = """
            #!/usr/bin/env python3
            import json, os, sys
            sys.stdout.reconfigure(encoding='utf-8', newline='')
            home = os.path.dirname(os.path.abspath(sys.argv[0]))
            def get(name):
                try:
                    with open(os.path.join(home, name), encoding='utf-8') as f:
                        return f.read()
                except OSError:
                    return ''
            def put(name, value, how='w'):
                with open(os.path.join(home, name), how, encoding='utf-8') as f:
                    f.write(value)
            MUTED, NORMAL, OFF, ACCENT = '\x1b[38;2;141;148;163m', '\x1b[38;2;229;229;231m', '\x1b[0m', '\x1b[1m\x1b[38;2;0;180;255m'
            args = sys.argv[1:]
            verb = args[1] if len(args) > 1 else ''
            typed = get('typed')
            swapped = get('swap') and int(get('reads') or 0) >= int(get('swap'))
            if verb == 'get':
                print(json.dumps({'result': {'pane': {'pane_id': 'w1:p1', 'tab_id': 'w1:t1', 'workspace_id': 'w1', 'agent': 'omp',
                    'agent_status': get('status'), 'cwd': '/work/sample', 'terminal_id': 't2' if swapped else 't1', 'scroll': {'offset_from_bottom': 0}}}}))
            elif verb == 'read':
                blank = int(get('blank') or 0)
                if blank and get('writes'):
                    put('blank', str(blank - 1))
                    sys.exit(0)
                count = int(get('reads') or 0) + 1
                put('reads', str(count))
                sugg = MUTED + get('suggest') + (' ' + 'x' * count if get('moving') else '') + OFF
                if typed:
                    # omp drops its meter and its suggestion when text arrives (hd-kiro-draft-copy-0101).
                    text = (MUTED if get('grey') else NORMAL) + typed + OFF
                else:
                    text = (ACCENT + get('meter') + OFF + ' ' if get('meter') else '') + sugg
                sys.stdout.write('\r\n'.join([
                    ' The sample checks ran; one of them failed.', '',
                    MUTED + '12s \u00b7 1.2K tok this turn' + OFF, '',
                    ' \u03c0 > \u2b22 sample-model > \U0001f4c1 ~/work/sample \u25b6\u2500\u2500\u2500\u250024%\u2500\u2500\u2500\u2500\u2503\u2500\u2500\u25001M\u2500',
                    MUTED + '\u2570\u2500 ' + OFF + text] + (['/zoom  a completion'] if get('list') and typed.endswith('z') else [])))
            elif verb in ('send-text', 'send-keys'):
                put('writes', args[3] + '\n', 'a')
                if verb == 'send-text':
                    if get('send') != 'refused':
                        put('typed', typed + args[3])
                    if get('send'):
                        sys.exit(1)
                elif args[3] == 'backspace' and get('stuck'):
                    sys.exit(1)
                elif args[3] == 'backspace':
                    put('typed', typed[:-1])
                elif args[3] == 'ctrl+u':
                    put('typed', '')
            elif args[:2] == ['agent', 'prompt']:
                put('submitted', typed + args[3] + '\n', 'a')
                put('typed', '')
        """.trimIndent() + "\n"
    }
}
