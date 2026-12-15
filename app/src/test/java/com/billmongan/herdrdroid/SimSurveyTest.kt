package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.claudeKeyOffer
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.moveKeys
import com.billmongan.herdrdroid.herdr.openCodeQuestionEditing
import com.billmongan.herdrdroid.herdr.paneDraftOf
import com.billmongan.herdrdroid.herdr.typedChatPair
import java.io.File
import org.junit.Test

/** Prints what the app's parsers read on the captures the simulation rows are built from. */
class SimSurveyTest {
    private val root: File? = javaClass.classLoader?.getResource("screens")?.let { File(it.toURI()) }

    private val wanted = listOf(
        "claude/captured-2.1.332-ask2-multiselect/tab1-60.visible.ansi",
        "claude/captured-2.1.329-two-questions/q1.ansi",
        "claude/captured-2.1.329-two-questions/q2.ansi",
        "claude/captured-2.1.332-four-questions/q1.txt",
        "claude/captured-2.1.332-four-questions/q2.txt",
        "claude/captured-2.1.332-four-questions/q4-submit.txt",
        "claude/captured-2.1.332-four-questions/review.txt",
        "claude/captured-2.1.334-queued/queued-while-writing.ansi",
        "claude/captured-2.1.334-queued/queued-behind-foreground-task.ansi",
        "claude/captured-2.1.334-queued/after-ctrl-enter.ansi",
        "claude/captured-2.1.334-foreground/script-foreground-queued.ansi",
        "codex/captured-2026-11-13/run-command.txt",
        "opencode/captured-2.3.2-dialogs/perm-134.ansi",
        "opencode/live-2026-11-21/question-2.3.2.txt",
        "opencode/live-2026-11-21/permission-shell-2.3.2.txt",
    )

    @Test fun survey() {
        val r = root ?: return
        val out = StringBuilder()
        for (rel in wanted) {
            val f = File(r, rel)
            if (!f.isFile) { out.append("== MISSING $rel\n"); continue }
            val agent = rel.substringBefore('/')
            val text = f.readText()
            val p = detectPrompt(forPhone(text), blocked = true, agent)
            out.append("== $rel\n")
            out.append("   draft=${paneDraftOf(text, agent)?.text}\n")
            out.append("   offer=${claudeKeyOffer(text, null, false)}\n")
            out.append("   ocEditing=${openCodeQuestionEditing(text)}\n")
            if (p == null) { out.append("   NO CARD\n"); continue }
            out.append("   q=${p.question.take(80)}\n")
            out.append("   tabs=${p.shownParts().tabs.map { it.title + (if (it.current) "*" else "") + (if (it.submit) "S" else "") }}\n")
            out.append("   multi=${p.multi} review=${p.terminalReview} ocForm=${p.openCodeForm} ocPerm=${p.openCodePermission} ocCustom=${p.openCodeCustom} esc=${p.escRejects} shortcuts=${p.shortcuts} typed=${p.answerRows().map { typedChatPair(p, it) }}\n")
            p.answerRows().forEach { c -> out.append("   [${c.keys}] ${c.label.take(44)} menu=${menuKeys(p, c)} move=${moveKeys(p, c)}\n") }
        }
        File("build/sim-survey.txt").writeText(out.toString())
        println(out)
    }
}