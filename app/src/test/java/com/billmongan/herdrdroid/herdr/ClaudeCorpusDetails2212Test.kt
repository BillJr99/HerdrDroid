package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ClaudeCorpusDetails2212Test {
    private val root: File = File(javaClass.classLoader!!.getResource("claudecorpus")!!.toURI())

    private fun readAnsi(capture: String): String {
        val base = File(root, capture).path
        val ansi = File("$base.visible.ansi")
        return if (ansi.isFile) ansi.readText() else File("$base.visible.txt").readText()
    }

    @Test fun singleAndMultiSelectOptionsCarryDescriptionsWithoutBleedingIntoLabels() {
        val longLabels = detectPrompt(readAnsi("q1-4opt-longlabels/t1-60"), true, "claude")!!
        assertEquals(
            listOf(
                "Migrate every stored profile to the new schema in one pass at startup",
                "Migrate lazily, one profile at a time, when each profile is first opened",
                "Keep the old schema and add a compatibility shim around every read",
                "Export everything to JSON, wipe the store and re-import it (Recommended)",
                "Type something.",
                "Chat about this",
            ),
            longLabels.choices.map { it.label },
        )
        assertEquals(
            listOf("One pass.", "Lazy.", "Shim.", "Clean slate.", null, null),
            longLabels.choices.map { it.description },
        )

        val longDesc = detectPrompt(readAnsi("q3-longdesc/t1-60"), true, "claude")!!
        val expectedLongDesc = "This option is described at length on purpose, so that the description wraps across several rows at narrow widths and the parser has to join the wrapped pieces back into one description without losing words."
        assertEquals("Scroll. $expectedLongDesc", longDesc.choices[0].description)
        assertEquals("Expand. $expectedLongDesc", longDesc.choices[1].description)
        assertEquals("Terminal. $expectedLongDesc", longDesc.choices[2].description)
        assertNull(longDesc.choices[3].description)
        assertNull(longDesc.choices[4].description)

        val multiLong = detectPrompt(readAnsi("q1-multi-longq-longlabels/t1-60"), true, "claude")!!
        assertTrue(multiLong.multi)
        assertEquals("Prune. $expectedLongDesc", multiLong.choices[0].description)
        assertEquals("Scan. $expectedLongDesc", multiLong.choices[1].description)
        assertEquals("Mail. $expectedLongDesc", multiLong.choices[2].description)
        assertNull(multiLong.choices[3].description)
        assertNull(multiLong.choices[4].description)

        val mixed = detectPrompt(readAnsi("q2-mixed/t2-134"), true, "claude")!!
        assertEquals(listOf("Pixel image.", "Pixel image.", "Preview image.", null, null), mixed.choices.map { it.description })
    }

    @Test fun previewCapturesExtractFocusedPreviewAndAllowChatNavigationWithSendGuard() {
        val multiline = detectPrompt(readAnsi("q1-preview-multiline/t1-134"), true, "claude")!!
        assertFalse(multiline.terminalReview)
        assertEquals("1", multiline.selected)
        assertEquals(
            "fun <T> retry(n: Int, f: () -> T): T {\n    repeat(n - 1) {\n        runCatching { return f() }\n        Thread.sleep(500)\n    }\n    return f()\n}",
            multiline.preview,
        )
        val chat = multiline.choices.last()
        assertEquals("Chat about this", chat.label)
        assertEquals(listOf("down", "down", "down", "enter"), menuKeys(multiline, chat))

        val multilineRaw = readAnsi("q1-preview-multiline/t1-134")
        assertNotNull(cardRegion(multilineRaw, multiline))
        val read = questionRead(multilineRaw, multiline, "claude", null, true)
        assertTrue(read.topped && read.complete)

        val focus3 = detectPrompt(readAnsi("q1-preview-multiline/focus3-134"), true, "claude")!!
        assertEquals("3", focus3.selected)
        assertTrue(focus3.preview!!.contains("Retry.of(\"net\", cfg)"))
        assertTrue(cardAnswerStillFits(multiline, multiline))
        assertFalse(cardAnswerStillFits(multiline, focus3))
        assertFalse(cardAnswerStillFits(multiline, multiline.copy(preview = "changed preview")))

        val narrow = detectPrompt(readAnsi("q1-preview-multiline/t1-60x21"), true, "claude")!!
        assertTrue(narrow.preview!!.contains("val r ="))
        assertTrue(narrow.preview!!.contains("4 lines hidden"))
        assertFalse(narrow.preview!!.contains("Notes:"))

        val shortPreview = detectPrompt(readAnsi("q1-preview-short/t1-134"), true, "claude")!!
        assertEquals("12:01 OK build 2.2.12", shortPreview.preview)
        val shortFocus2 = detectPrompt(readAnsi("q1-preview-short/focus2-134"), true, "claude")!!
        assertEquals("12:01 [job=nightly] OK build 2.2.12 (47m)", shortFocus2.preview)
        assertTrue(cardAnswerStillFits(shortPreview, shortPreview))
        assertFalse(cardAnswerStillFits(shortPreview, shortFocus2))

        val tabbedPreview = detectPrompt(readAnsi("q2-preview/t1-60"), true, "claude")!!
        assertEquals("HerdrDroid", tabbedPreview.preview)
        assertEquals(listOf("Title only", "Title and badge", "Chat about this"), tabbedPreview.choices.map { it.label })
        assertEquals(listOf("down", "down", "enter"), menuKeys(tabbedPreview, tabbedPreview.choices.last()))
        assertNotNull(cardRegion(readAnsi("q2-preview/t1-60"), tabbedPreview))
    }

    @Test fun clippedSingleQuestionIsNeverAnswerableWithTruncatedTitle() {
        val clipped = detectPrompt(readAnsi("q1-4opt-longlabels/t1-60x21"), true, "claude")!!.forCard()
        assertTrue(clipped.terminalReview)
        assertTrue(clipped.choices.isEmpty())
        assertTrue(clipped.topOffScreen)
        assertNull(menuKeys(clipped, Choice("1", "1", false)))
    }

    @Test fun plainTextLabelContinuationDoesNotSwallowLowercaseDescription() {
        val plainDialog = """
──────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
 ☐ Color

Which color should the status badge use?

❯ 1. Blue (Recommended)
     fast, zero-config option.
  2. Green
     uses existing theme tokens
  3. Type something.
──────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
  4. Chat about this

Enter to select · ↑/↓ to navigate · Esc to cancel
        """.trimIndent()
        val p = detectPrompt(plainDialog, true, "claude")!!
        assertFalse(p.terminalReview)
        assertEquals(listOf("Blue (Recommended)", "Green", "Type something.", "Chat about this"), p.choices.map { it.label })
        assertEquals(listOf("fast, zero-config option.", "uses existing theme tokens", null, null), p.choices.map { it.description })

        val plainWrapped = File(root, "q1-4opt-longlabels/t1-60.visible.txt").readText()
        val wrapped = detectPrompt(plainWrapped, true, "claude")!!
        assertFalse(wrapped.terminalReview)
        assertEquals(
            listOf(
                "Migrate every stored profile to the new schema in one pass at startup",
                "Migrate lazily, one profile at a time, when each profile is first opened",
                "Keep the old schema and add a compatibility shim around every read",
                "Export everything to JSON, wipe the store and re-import it (Recommended)",
                "Type something.",
                "Chat about this",
            ),
            wrapped.choices.map { it.label },
        )
        assertEquals(listOf("One pass.", "Lazy.", "Shim.", "Clean slate.", null, null), wrapped.choices.map { it.description })
    }

    @Test fun clippedOrMalformedPreviewBoxAndExtraRowsAfterRuleReturnReview() {
        val clippedPreview = """
──────────────────────────────────────────────────────────
 ☐ Log format

Which log line format should we use?

  1. Compact                    ┌──────────────────────┐
❯ 2. Verbose                    │ 12:01 [job=nightly]  │
  3. JSON                       │ OK build 2.2.12      │
──────────────────────────────────────────────────────────
  Chat about this

Enter to select · ↑/↓ to navigate · n to add notes · Esc to cancel
        """.trimIndent()
        val clippedPrompt = detectPrompt(clippedPreview, true, "claude")!!.forCard()
        assertTrue(clippedPrompt.terminalReview)
        assertTrue(clippedPrompt.choices.isEmpty())

        val extraRowAfterRule = """
──────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
 ☐ Log format

Which log line format should we use?

❯ 1. Compact                      ┌───────────────────────────────────────────┐
  2. Verbose                      │ 12:01 OK build 2.2.12                     │
  3. JSON                         └───────────────────────────────────────────┘

                                  Notes: press n to add notes

──────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────
  Unexpected row before Chat
  Chat about this

Enter to select · ↑/↓ to navigate · n to add notes · Esc to cancel
        """.trimIndent()
        val extraPrompt = detectPrompt(extraRowAfterRule, true, "claude")!!.forCard()
        assertTrue(extraPrompt.terminalReview)
        assertTrue(extraPrompt.choices.isEmpty())
    }

    @Test fun realFocusOnChatInPreviewLayoutParsesChatFocusAndNavigatesUp() {
        val raw = readAnsi("q1-preview-short/focus-chat-134")
        val c = detectPrompt(raw, true, "claude")!!.forCard()
        assertFalse(c.terminalReview)
        assertEquals(listOf("Compact", "Verbose", "JSON", "Chat about this"), c.choices.map { it.label })
        assertEquals("4", c.selected)
        assertEquals(listOf("up", "up", "up", "enter"), menuKeys(c, c.choices[0]))
        assertEquals(listOf("enter"), menuKeys(c, c.choices.last()))
        assertTrue(c.preview?.contains("""{"t":"12:01","ok":true}""") == true)
        assertNotNull(cardRegion(raw, c))
        val qr = questionRead(raw, c, "claude", null, true)
        assertTrue(qr.topped && qr.complete)
    }

    @Test fun trustFolderParagraphStopsBeforeSeparateWarningWithoutBlankLine() {
        val screen = """
─────────────────────────────────────────────────────────
 Accessing workspace:

 /var/tmp/hd2212cc-trust-wd

 Quick safety check: Is this a project you created or
 one you trust? (Like your own code, a well-known open
 source project, or work from your team). If not, take a
 moment to review what's in this folder first.
 Untrusted projects can run hooks or MCP servers here.

 Security guide

 ❯ No, exit
   Yes, I trust this folder

 Enter to confirm · Esc to cancel
        """.trimIndent()
        val p = detectPrompt(screen, true, "claude")!!
        assertTrue(p.question.endsWith("review what's in this folder first."))
        assertFalse("Untrusted projects" in p.question)
    }
}
