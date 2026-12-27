package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.shq
import org.json.JSONObject

// Only small regular files, newest first. Server-generated ids depend on the terminal's line breaks.
internal val serverHintsCommand = "python3 -I -B -c " + shq("""
import heapq, os, re, stat
folder = os.path.expanduser("~/.local/share/user-suggestions/coordinator")
if not os.path.isdir(folder) or os.path.islink(folder) or os.path.islink(os.path.dirname(folder)):
    raise SystemExit
def files():
    for f in os.scandir(folder):
        if not re.fullmatch(r"P-[0-9a-f]{16}[.]json", f.name):
            continue
        try:
            s = f.stat(follow_symlinks=False)
            if stat.S_ISREG(s.st_mode) and s.st_size <= 8192:
                yield s.st_mtime_ns, f.path
        except OSError:
            pass
for _, path in heapq.nlargest(80, files()):
    try:
        with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as f:
            if stat.S_ISREG(os.fstat(f.fileno()).st_mode):
                data = f.read(8193)
                if len(data) <= 8192:
                    print("coordinator/" + os.path.basename(path)[:-5], data.decode().replace(chr(10), "").replace(chr(13), ""))
    except (OSError, UnicodeError):
        pass
""".trimIndent())

private val hash = Regex("[a-f0-9]{64}")
internal val AdviceQuestion.sourceKey get() = pane.id + ":" + question.foldSpaces()

private fun String.foldSpaces() = trim().replace(Regex("""[\s\p{Z}]+"""), " ")

internal fun serverQuestion(o: JSONObject, file: String, open: List<AdviceQuestion>): AdviceQuestion? {
    val digest = o.opt("digest") as? String ?: return null
    val question = o.opt("question") as? String ?: return null
    val id = "P-" + digest.take(16)
    if (!hash.matches(digest) || file != "coordinator/$id" || o.opt("id") != id) return null
    return open.singleOrNull { !it.permission && it.pane.id == o.opt("pane") && it.question.foldSpaces() == question.foldSpaces() }
}

/** A wrapped label can end at the right edge. Never guess between similar choices. */
internal fun AdviceQuestion.serverOption(answer: String): String? {
    val words = answer.foldSpaces()
    return options.singleOrNull { it == answer || words.length >= 8 && it.foldSpaces().startsWith(words) }
}
