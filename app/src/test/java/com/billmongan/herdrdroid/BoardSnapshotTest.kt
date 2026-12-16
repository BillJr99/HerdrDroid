package com.billmongan.herdrdroid

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.ui.BoardScreen
import com.billmongan.herdrdroid.ui.BoardSource
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BoardSnapshotTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun card(id: String, title: String, status: String, owner: String = "editor") = BoardCard(
        JSONObject().put("id", id).put("title", title).put("status", status).put("owner", owner)
            .put("next", "Do the next thing").put("updated", "2026-11-30T10:15:00")
            .put("rev", "a".repeat(40)).put("incarnation", "i1"),
    )

    private val cards = listOf(
        card("a", "Alpha", "backlog"),
        card("b", "Bravo", "doing"),
        card("c", "Charlie", "doing"),
    )

    private fun snapshotTaskType(recordProperty: String?): RoborazziTaskType =
        if (recordProperty == "true") RoborazziTaskType.Record else RoborazziTaskType.Verify

    @Test fun plainTestRunDefaultsToVerifyMode() {
        assertEquals(RoborazziTaskType.Verify, snapshotTaskType(null))
        assertEquals(RoborazziTaskType.Verify, snapshotTaskType("false"))
        assertEquals(RoborazziTaskType.Record, snapshotTaskType("true"))
    }

    @Test fun boardScreen() {
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First", online = true)),
                state = mapOf("one" to BoardServer("store", loaded = true, cards = cards.associateBy { it.id })),
                onMenu = {}, onBack = {}, onRefresh = {},
                onDetail = { _, _ -> null },
                onCreate = { _, _ -> }, onEdit = { _, _, _ -> }, onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
            )
        }
        // Force Verify mode on plain testDebugUnitTest runs while still honoring -Proborazzi.test.record=true.
        val mode = snapshotTaskType(System.getProperty("roborazzi.test.record"))
        rule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/board.png",
            roborazziOptions = RoborazziOptions(taskType = mode),
        )
    }
}
