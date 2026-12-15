package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.claudeKeyOffer
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.moveKeys
import com.billmongan.herdrdroid.herdr.paneDraftOf
import com.billmongan.herdrdroid.herdr.sendNowRoute
import com.billmongan.herdrdroid.herdr.Status
import java.io.File
import org.junit.Test

/** Prints what the app's own parsers read on each top-level screen fixture, for the simulation matrix. */
class SimSurveyTest {
    private val root: File? = javaClass.classLoader?.getResource("screens")?.let { File(it.toURI()) }

    @Test fun survey() {
        val r = root ?: return
        val out = StringBuilder()
        r.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".ansi") && it.parentFile.parentFile == r }
            .sortedBy { it.path }
            .forEach { f ->
                val agent = f.parentFile.name
                val text = f.readText()
                val p = detectPrompt(forPhone(text), blocked = true, agent)
                out.append("== ${agent}/${f.name}\n")
                out.append("   draft=${paneDraftOf(text, agent)?.text}\n")
                out.append("   offer=${claudeKeyOffer(text, null, false)}\n")
                for (s in listOf(Status.IDLE, Status.WORKING)) out.append("   route[$s]=${sendNowRoute(agent, s, text)}\n")
                if (p == null) { out.append("   NO CARD\n"); return@forEach }
                out.append("   kind=${p.kind()} question=${p.question}\n")
                out.append("   multi=${p.multi} tabs=${p.shownParts().tabs.map { it.title + (if (it.current) "*" else "") + (if (it.submit) "S" else "") }}\n")
                out.append("   terminalReview=${p.terminalReview} ocForm=${p.openCodeForm} ocPerm=${p.openCodePermission} esc=${p.escRejects} shortcuts=${p.shortcuts}\n")
                p.answerRows().forEach { c -> out.append("   [${c.keys}] ${c.label} menu=${menuKeys(p, c)} move=${moveKeys(p, c)}\n") }
            }
        File("build/sim-survey.txt").writeText(out.toString())
        println(out)
    }
}

private fun com.billmongan.herdrdroid.herdr.Prompt.kind(): String = when {
    openCodePermission -> "opencode-permission"
    openCodeForm -> "opencode-form"
    codexQuestion -> "codex-question"
    else -> if (choices.isNotEmpty()) "card" else "fallback"
}