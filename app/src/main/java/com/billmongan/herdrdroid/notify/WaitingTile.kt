package com.billmongan.herdrdroid.notify

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.billmongan.herdrdroid.MainActivity
import com.billmongan.herdrdroid.R
import com.billmongan.herdrdroid.questions.QuestionsAggregator

/** The latest Questions count, shared by the tile, the summary notification and the app. */
object WaitingTileState {
    @Volatile var aggregator: QuestionsAggregator? = null
    @Volatile var count: Int = 0
    /** 2.2.33: approvals in the servers' queues, which the aggregator does not know. */
    @Volatile var queued: Int = 0
    /** 2.2.33: finished agents whose message asks you something. */
    @Volatile var asked: Int = 0
    /** 2.3.7: total list count from [AppViewModel.openQuestionCount], kept aligned while the feed is hidden. */
    @Volatile var total: Int? = null

    /** Notes the counts and asks Android to draw the tile again. */
    internal fun show(app: Context, agg: QuestionsAggregator, queued: Int, asked: Int = 0, totalCount: Int? = null) {
        aggregator = agg
        this.queued = queued
        this.asked = asked
        this.total = totalCount
        count = totalCount ?: (agg.openCount() + queued + asked)
        runCatching { TileService.requestListeningState(app, ComponentName(app, WaitingTile::class.java)) }
    }
}

/** The quick-settings tile: it reads the waiting count and opens the Questions screen. */
class WaitingTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val count = WaitingTileState.total ?: WaitingTileState.aggregator?.let { it.openCount() + WaitingTileState.queued + WaitingTileState.asked } ?: WaitingTileState.count
        val locked = deviceLocked()
        tile.label = tileLabel(count, locked)
        tile.state = if (count > 0 && !locked) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(this, R.drawable.ic_notify)
        tile.contentDescription = tileLabel(count, locked)
        tile.updateTile()
    }

    // Below API 34 the PendingIntent overload does not exist, so the Intent overload is the only
    // one there; lint's StartActivityAndCollapseDeprecated is a false positive on that branch.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val intent = openQuestionsIntent(this)
        val pi = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (Build.VERSION.SDK_INT >= 34) {
            // hd2218 L4: a tile tap requires unlock before it opens the Questions screen.
            unlockAndRun { startActivityAndCollapse(pi) }
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(intent)
        }
    }

    /** hd2218 L4: the lock screen is showing, or the device is secured, so the tile hides the count. */
    private fun deviceLocked(): Boolean =
        Build.VERSION.SDK_INT >= 34 && (isLocked || isSecure)

    companion object {
        /** The Questions intent for a tile tap: NEW_TASK is required from a Service context (H3). */
        internal fun openQuestionsIntent(ctx: Context): Intent =
            Intent(ctx, MainActivity::class.java)
                .putExtra(Notify.EXTRA_QUESTIONS, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        /** The lock-screen-safe label: no count, so the lock screen leaks nothing. */
        internal fun lockedTileLabel(): String = "Waiting"

        /** The tile label: the waiting count, or the count-free label while the device is locked. */
        internal fun tileLabel(count: Int, locked: Boolean): String =
            if (locked) lockedTileLabel() else tileLabel(count)

        /** The unlocked tile label (the count). */
        internal fun tileLabel(count: Int): String = if (count == 1) "1 waiting" else "$count waiting"
    }
}
