package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.ClaudeOffer
import com.billmongan.herdrdroid.herdr.agentWorking
import com.billmongan.herdrdroid.herdr.claudeKeyOffer
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.moveKeys
import com.billmongan.herdrdroid.herdr.paneDraftOf
import com.billmongan.herdrdroid.herdr.parseQuota
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.alertPlan
import java.io.File
import org.junit.Test

/** Prints what the app reads on each sim fixture, so the rows assert the real parse. */
class SimSurveyTest {
    private val root: File? = javaClass.classLoader?.getResource("screens")?.let { File(it.toURI()) }

    @Test fun survey() {
        val r = root ?: return
        val out = StringBuilder()
        r.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".ansi") && it.parentFile.name == "sim" }
            .sortedBy { it.path }
            .forEach { f ->
                val agent = f.parentFile.parentFile.name
                val text = f.readText()
                val p = detectPrompt(forPhone(text), blocked = true, agent)
                val pIdle = detectPrompt(forPhone(text), blocked = false, agent)
                out.append("== ${agent}/${f.name}\n")
                out.append("   draft=${paneDraftOf(text, agent)?.text}\n")
                out.append("   offer=${claudeKeyOffer(text, null, false)}\n")
                out.append("   quota=${parseQuota(text).map { it.label + "=" + it.usedPercent + (it.resets?.let { r -> "@" + r } ?: "") }}\n")
                out.append("   workingIdle=${agentWorking(Status.IDLE, text)} workingWorking=${agentWorking(Status.WORKING, text)}\n")
                val p2 = p ?: pIdle
                if (p2 == null) { out.append("   NO CARD (blocked=$p idle=$pIdle)\n"); return@forEach }
                out.append("   q=${p2.question.take(90)}\n")
                out.append("   tabs=${p2.shownParts().tabs.map { it.title + (if (it.current) "*" else "") + (if (it.submit) "S" else "") }}\n")
                out.append("   multi=${p2.multi} review=${p2.terminalReview} ocForm=${p2.openCodeForm} ocPerm=${p2.openCodePermission} ocCustom=${p2.openCodeCustom} esc=${p2.escRejects} shortcuts=${p2.shortcuts}\n")
                out.append("   notif=${alertPlan(p2, agent).buttons.map { it.title + ":" + (it.choice?.keys ?: if (it.esc) "esc" else if (it.reply) "reply" else "-") }}\n")
                p2.answerRows().forEach { c -> out.append("   [${c.keys}] ${c.label.take(46)} menu=${menuKeys(p2, c)} move=${moveKeys(p2, c)}\n") }
            }
        File("build/sim-survey.txt").writeText(out.toString())
        println(out)
    }
}