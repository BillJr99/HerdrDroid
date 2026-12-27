package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2.17 (hd2217-agy-tasks-draft, the user 2026-12-13): agy draws its background task list BELOW the
 * empty "> " composer, between two rules, and the list must never be read as a typed draft. The
 * composer read stops at the composer's closing rule; the task rows and the /tasks footer are not
 * draft text. A real typed line after "> " still is.
 */
class AgyTasksDraft2217Test {
    private fun res(name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2217/agy/$name")) { name }.readText()

    @Test fun theTaskListUnderTheComposerIsNotADraft() {
        val screen = res("tasks-under-composer.txt")
        assertNull("agy task rows under the composer must not be a draft", composerDraftOf(screen, "agy"))
        assertNull(paneDraftOf(screen, "agy"))
    }

    @Test fun typedTextAfterThePromptIsStillADraft() {
        val screen = res("tasks-under-composer.txt").replace("\n>\n", "\n> fix the build\n")
        assertEquals("fix the build", composerDraftOf(screen, "agy")?.text)
    }
}
