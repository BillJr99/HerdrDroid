package com.billmongan.herdrdroid.herdr

/**
 * The model shown on the third line of the pane screen's title bar (2.1.4), learned without typing
 * into the pane. Sources, best first:
 *  1. [known]: the model the app already holds for the pane (the agent's footer, read with each
 *     preview, or for Claude the latest "model" in its own session log), plus any effort.
 *  2. The open pane's screen: the agent's footer ([footerModel]), then Claude's start-up banner
 *     ("▝▜█████▛▘  Opus 5.5 · Claude Max").
 *  3. The terminal title herdr reports, only when it holds a model id ("claude-opus-5-5",
 *     "gpt-6.2-sol", "gemini-…", "grok-4.7", "mistral-…").
 * Null when none of them names a model: the line is left off rather than guessed.
 */
fun headerModel(agent: String?, known: String?, screen: String = "", terminalTitle: String = ""): String? {
    val found = known?.trim()?.takeIf { it.isNotEmpty() && !(isPiFooterAgent(agent) && isPiFooterAgent(it)) }
        ?: footerModel(agent, screen)
        ?: bannerModel(agent, screen)
        ?: titleModel(terminalTitle)
    return found?.let { tidyHeaderModel(agent, it) }?.takeIf { it.isNotBlank() }
}

/** [Herdr.logModels]'s reader: each argument is a pane, its folder and its session (an id, or a log file), tab-separated. */
internal val LOG_MODELS_PY = """
import glob, json, os, re, sys
out = {}
for arg in sys.argv[1:]:
    pid, cwd, session = arg.split("\t", 2)
    if session.endswith(".jsonl"):
        if not os.path.isfile(session):
            continue
        with open(session, "rb") as h:
            h.seek(max(0, os.path.getsize(session) - 262144))
            tail = h.read().decode("utf-8", "replace").splitlines()
        for line in reversed(tail):
            if '"responseModel"' not in line:
                continue
            try:
                m = json.loads(line)["message"]
                if m["role"] == "assistant" and m["responseModel"]:
                    out[pid] = [str(m["model"]), str(m["responseModel"])]
                    break
            except (ValueError, KeyError, TypeError):
                continue
        continue
    d = os.path.join(os.path.expanduser("~"), ".claude", "projects", re.sub(r"[^A-Za-z0-9]", "-", cwd))
    fs = glob.glob(os.path.join(d, "*.jsonl"))
    if not fs:
        continue
    own = os.path.join(d, session + ".jsonl")
    f = own if own in fs else max(fs, key=os.path.getmtime)
    with open(f, "rb") as h:
        h.seek(max(0, os.path.getsize(f) - 262144))
        tail = h.read().decode("utf-8", "replace")
    ms = [m for m in re.findall(r'"model"\s*:\s*"([^"]+)"', tail) if m.startswith("claude")]
    if ms:
        out[pid] = ms[-1]
print(json.dumps(out))
""".trimIndent()

/** What a pi session log says of its newest reply: the model it was [asked] of, and the one that [answered]. */
internal data class AnsweredModel(val asked: String, val answered: String)

/** By session log file, as [Herdr.logModels] last read it. */
internal val answeredModels = androidx.compose.runtime.mutableStateMapOf<String, AnsweredModel>()

/**
 * 2.2.32: [model] as the lists show it. A route such as "llmproxy/longcat · medium" doesn't say which model
 * answers, so the one that answered the pane's last reply on that same route comes first:
 * "LongCat-2.5 · medium · via llmproxy/longcat".
 */
internal fun withAnsweredModel(pane: Pane?, model: String?): String? {
    val reply = pane?.sessionLog?.let { answeredModels[it] } ?: return model
    val route = model?.substringBefore(" · ")
    return if (route != reply.asked || route == reply.answered) model else "${reply.answered}${model.removePrefix(route)} · via $route"
}

/**
 * Grok's composer footer carries its approval mode after the model ("Grok 4.7 (high) ·
 * auto-review"); the title bar shows the model and its effort only ("Grok 4.7 (high)").
 */
fun tidyHeaderModel(agent: String?, model: String): String {
    val m = model.trim()
    return when (agent?.lowercase()) {
        "grok" -> m.replace(Regex("""\s+·\s+(?!(?:none|minimal|low|medium|high|xhigh|max)$)[A-Za-z][\w -]*$""", RegexOption.IGNORE_CASE), "").trim()
        else -> m
    }
}

// 2.2.15 (Claude Code 2.1.337): its banner's second row now ends in "▀" ("▝▜██████▀  Opus 5.5 · Claude Ultra").
private val BANNER = Regex("""^\s*[▐▛▜▌▝▘▗▖▙▟█▀▄]+\s+((?:Opus|Sonnet|Haiku|Fable)\s+\d+(?:\.\d+)?(?:\s+\(1M(?: context)?\))?)\s+·""")

/** Claude's start-up banner, while it is still on the screen: "▝▜█████▛▘  Opus 5.5 · Claude Max". */
fun bannerModel(agent: String?, screen: String): String? {
    if (agent?.lowercase() != "claude") return null
    return screen.lines().firstNotNullOfOrNull { BANNER.find(it)?.groupValues?.get(1)?.trim() }
}

private val TITLE_MODEL = Regex(
    """(?i)(?<![\w.-])(claude-(?:opus|sonnet|haiku|fable)-\d+(?:-\d{1,2})?(?:-\d{8})?(?:\[1m])?|gpt-\d+(?:\.\d+)?(?:-[a-z0-9]+)*|gemini-[a-z0-9][\w.-]*|grok-\d[\w.-]*|mistral-[a-z0-9][\w.-]*)(?![\w.-])""",
)

/**
 * A model id inside a terminal title. Agents mostly put the conversation's name there ("Select
 * argon model | codex", "user@labbox2: ~"), so only a real model id counts.
 */
fun titleModel(title: String): String? {
    val id = TITLE_MODEL.find(title)?.groupValues?.get(1) ?: return null
    return if (id.startsWith("claude-", ignoreCase = true)) prettyClaudeModel(id.lowercase()) else id
}
