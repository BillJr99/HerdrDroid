package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.PI_CUT_TITLE
import com.billmongan.herdrdroid.herdr.PiCall
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.withPiLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3.0: pi 1.10.0's ctx.ui.confirm over a long command, read from a live pane. pi cuts the screen from the bottom, so
 * the closing rule, pi's footer, the key hint, "No" or "Yes" can each be missing. phone-* are 44x22, wide-* 92x28.
 */
class PiLongDialog230Test {
    private fun read(name: String) = forPhone(checkNotNull(javaClass.getResource("/captures/hd230-pi/$name.ansi")) { name }.readText())
    private fun script(n: Int, long: Boolean) = (listOf("python3 - <<'PY'") + (0 until n - 2).map {
        if (long) "value_$it = compute($it)  # step $it of the script, padded so that it is long enough to wrap on a phone" else "v$it = f($it)"
    } + "PY").joinToString("\n")

    private val captures = (7..17).map { "phone-%02d".format(it) to script(it, false) } +
        listOf(3, 20, 80).map { "phone-long-$it" to script(it, true) } + listOf(3, 20, 80).map { "wide-$it" to script(it, true) }

    @Test fun everyShapeOfTheOpenDialogGivesACard() {
        val silent = captures.map { it.first }.filter { detectPrompt(read(it), true, "pi") == null }
        assertEquals(emptyList<String>(), silent)
    }

    @Test fun eachCardOffersTheWholeAnswerOrSaysThatPartIsOffScreen() {
        for ((name, _) in captures) {
            val p = checkNotNull(detectPrompt(read(name), true, "pi")) { name }
            if (p.question != PI_CUT_TITLE) assertEquals(name, listOf("Yes", "No"), p.choices.map { it.label })
        }
    }

    @Test fun withTheLogACutDialogShowsTheWholeCommand() {
        for ((name, command) in captures) {
            val p = checkNotNull(detectPrompt(read(name), true, "pi")) { name }
            if (p.question != PI_CUT_TITLE) continue
            val card = checkNotNull(withPiLog(p, listOf(PiCall("c1", command))))
            assertEquals(name, command, card.parts!!.command)
            assertEquals(name, listOf("Yes", "No"), card.choices.map { it.label })
        }
    }

    /** The same rows while herdr does not say pi waits are not proof of an open dialog when pi's own footer is missing. */
    @Test fun rowsWithoutFooterAreNoCardUnlessPiIsBlocked() {
        assertNull(detectPrompt(read("phone-long-80"), false, "pi"))
        assertTrue(detectPrompt(read("phone-long-80"), true, "pi") != null)
    }
}
