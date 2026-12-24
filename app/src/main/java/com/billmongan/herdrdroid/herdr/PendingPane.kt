package com.billmongan.herdrdroid.herdr

/** 2.3.2: a pane to open once [serverId] connects. Pane ids repeat across servers, so the server goes with it. */
internal data class PendingPane(val serverId: String, val paneId: String) {
    companion object {
        /** The pane to open on [connected], from the first of [waiting] that belongs to it. */
        fun on(connected: String, vararg waiting: PendingPane?): String? =
            waiting.firstOrNull { it?.serverId == connected }?.paneId
    }
}
