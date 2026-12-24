package com.billmongan.herdrdroid.herdr

/**
 * 2.3.2: one window of an agent's quota as it reads now, for a per task limit. [at]: when the figure was read.
 * [old]: why it can't stop anything, or null.
 */
internal data class BudgetReading(val window: String, val percent: Double, val at: Long, val resets: String? = null,
    val estimated: Boolean = false, val old: String? = null)

/** STOPPED: Stop was sent. UNSURE: it may have been (the link dropped, or the app ended while sending). */
internal enum class BudgetState { ARMED, STOPPED, UNSURE }

/**
 * "Stop and ask after [more] % of [window]", counted from [base]. [last] is the newest figure that counted, read at
 * [lastAt]. It belongs to the agent that was in the pane when it was set.
 */
internal data class TaskBudget(val agent: String, val terminalId: String?, val sessionId: String?, val window: String, val more: Int,
    val base: Double, val last: Double, val lastAt: Long, val resets: String? = null, val estimated: Boolean = false,
    val state: BudgetState = BudgetState.ARMED) {
    val stopsAt: Double get() = base + more
    fun holds(pane: Pane): Boolean = false
    fun read(r: BudgetReading?): TaskBudget = this
    fun due(r: BudgetReading?): Boolean = false

    companion object {
        fun set(pane: Pane, r: BudgetReading?, more: Int): TaskBudget? = null
    }
}
