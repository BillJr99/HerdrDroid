package com.billmongan.herdrdroid.notify

import android.app.PendingIntent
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
}

/** The quick-settings tile: it reads the waiting count and opens the Questions screen. */
class WaitingTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val count = WaitingTileState.aggregator?.openCount() ?: WaitingTileState.count
        tile.label = tileLabel(count)
        tile.state = if (count > 0) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(this, R.drawable.ic_notify)
        tile.contentDescription = tileLabel(count)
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
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(pi) else startActivityAndCollapse(intent)
    }

    companion object {
        /** The Questions intent for a tile tap: NEW_TASK is required from a Service context (H3). */
        internal fun openQuestionsIntent(ctx: Context): Intent =
            Intent(ctx, MainActivity::class.java)
                .putExtra(Notify.EXTRA_QUESTIONS, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        /** The lock-screen-safe text: no pane, command or answer. */
        internal fun tileLabel(count: Int): String = if (count == 1) "1 waiting" else "$count waiting"
    }
}
