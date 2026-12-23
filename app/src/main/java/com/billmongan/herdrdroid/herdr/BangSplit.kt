package com.billmongan.herdrdroid.herdr

/*
 * 2.2.33 (the user: "When 2.2.33 proposes to run multiple commands and I hit run it should issue each of them as separate
 * ! Commands"). Cuts a proposed script into the commands a person would type one at a time. It only cuts where that is
 * certain: anything that stays open at the end (a quote, a bracket, a here-document, a block) leaves the script whole.
 */
internal object BangSplit {
    private val OPENS = setOf("if", "case", "for", "while", "until", "select")
    private val CLOSES = setOf("fi", "esac", "done")
    /** A word after one of these is a command's first word again. */
    private val LEADS = setOf("then", "do", "else", "elif", "!", "{", "if", "while", "until")
    private val FUNCTION_HEAD = Regex("""^\s*(?:function\s+[\w.:-]+(?:\s*\(\s*\))?|[\w.:-]+\s*\(\s*\))\s*$""")
    private val PROMPT = Regex("""^(?:[$!] +)+""")

    private class Line { var comment = -1; var backslash = false; var operator = false }

    private class State {
        var quote: Char? = null
        var parens = 0
        var braces = 0
        var blocks = 0
        var cases = 0
        /** Here-documents still to be read: the end word, and whether tabs before it count for nothing. */
        val docs = ArrayDeque<Pair<String, Boolean>>()
        var broken = false
        val open get() = quote != null || parens > 0 || braces > 0 || blocks > 0 || docs.isNotEmpty()
    }

    /** The commands of [script] in order; the script alone, as written, when it can't be cut with certainty. */
    fun split(script: String): List<String> {
        val out = mutableListOf<String>()
        val s = State()
        val command = StringBuilder()
        /** How the next line joins [command]: null for a line of its own. */
        var join: String? = null
        var more = false
        for (raw in script.replace("\r\n", "\n").split('\n')) {
            if (s.docs.isNotEmpty()) {
                command.append('\n').append(raw)
                val (end, tabs) = s.docs.first()
                if ((if (tabs) raw.trimStart('\t') else raw) == end) s.docs.removeFirst()
                if (s.docs.isEmpty() && !s.open && !more) { out += command.toString(); command.clear() }
                join = null
                continue
            }
            var line = raw
            // Inside a block, a line stays as written.
            if (command.isEmpty()) {
                line = line.trimStart().replaceFirst(PROMPT, "")
                if (line.isBlank() || line.startsWith("#")) continue
            }
            // A comment or a blank line between an operator and its command changes nothing.
            if (more && s.quote == null && (line.isBlank() || line.trimStart().startsWith("#")) && join == " ") continue
            val quoted = s.quote != null
            val l = read(line, s)
            when {
                command.isEmpty() -> command.append(line)
                // The shell only drops the backslash and the line break; outside quotes, one space does for the rest.
                join == "" -> command.append(when {
                    quoted || line.firstOrNull()?.isWhitespace() != true -> line
                    command.last().isWhitespace() -> line.trimStart()
                    else -> " " + line.trimStart()
                })
                join == " " && !quoted -> command.append(' ').append(line.trimStart())
                else -> command.append('\n').append(line)
            }
            more = l.backslash || l.operator || FUNCTION_HEAD.matches(line)
            join = when {
                l.backslash -> { command.setLength(command.length - 1); "" }
                // A comment before the break would swallow what is joined behind it.
                l.operator && l.comment < 0 && s.quote == null && s.docs.isEmpty() -> " "
                else -> null
            }
            if (s.broken) return listOf(script)
            if (!s.open && !more) { out += command.toString().trim(); command.clear() }
        }
        return if (command.isNotEmpty() || s.open || more) listOf(script) else out
    }

    /** Follows one line through quotes, brackets, keywords, operators and here-documents. */
    private fun read(line: String, s: State): Line {
        val r = Line()
        val word = StringBuilder()
        var plain = true
        var first = true
        var last = ""
        fun end() {
            if (word.isEmpty()) return
            val w = word.toString()
            if (plain && first) when (w) {
                in OPENS -> { s.blocks++; if (w == "case") s.cases++ }
                in CLOSES -> { if (--s.blocks < 0) s.broken = true; if (w == "esac") s.cases-- }
                "{" -> s.braces++
                "}" -> if (--s.braces < 0) s.broken = true
            }
            first = plain && first && (w in LEADS || '=' in w)
            word.clear()
            plain = true
            last = "word"
        }
        var i = 0
        while (i < line.length) {
            val c = line[i]
            val q = s.quote
            if (q != null) {
                if (c == q) s.quote = null else if (c == '\\' && q != '\'') i++
                i++
                continue
            }
            when {
                c == '\\' -> {
                    if (i == line.length - 1) { r.backslash = true; break }
                    word.append(line[i + 1]); plain = false; i += 2; continue
                }
                c == '\'' || c == '"' || c == '`' -> { s.quote = c; word.append(c); plain = false }
                c == '#' && (i == 0 || line[i - 1] in " \t;&|()") -> { r.comment = i; break }
                c == ' ' || c == '\t' -> end()
                c == ';' || c == '&' || c == '|' -> {
                    end()
                    // "2>&1" and ">|" are one redirection, not an operator.
                    if (i > 0 && line[i - 1] in "<>") { i++; continue }
                    first = true
                    val two = line.getOrNull(i + 1)
                    last = if (c == '&' && two == '&') "&&" else if (c == '|') "|" else if (c == ';') ";" else "&"
                    if (two == c || c == '|' && two == '&') i++
                }
                c == '(' -> { end(); if (s.cases == 0) s.parens++; first = true; last = "(" }
                c == ')' -> { end(); if (s.cases == 0) { if (--s.parens < 0) s.broken = true } else first = true; last = ")" }
                c == '<' && line.getOrNull(i + 1) == '<' && line.getOrNull(i + 2) != '<' -> {
                    end()
                    var j = i + 2
                    val tabs = line.getOrNull(j) == '-'
                    if (tabs) j++
                    while (line.getOrNull(j) == ' ') j++
                    val name = line.substring(j).takeWhile { it !in " \t;&|<>()" }
                    val endWord = name.filterNot { it == '\'' || it == '"' || it == '\\' }
                    if (endWord.isEmpty()) s.broken = true else s.docs.addLast(endWord to tabs)
                    i = j + name.length
                    last = "word"
                    continue
                }
                c == '<' && line.getOrNull(i + 1) == '<' -> { end(); i += 3; continue }
                else -> word.append(c)
            }
            i++
        }
        end()
        r.operator = s.quote == null && (last == "&&" || last == "|")
        return r
    }
}
