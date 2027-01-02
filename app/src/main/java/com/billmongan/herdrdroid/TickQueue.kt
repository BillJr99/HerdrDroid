package com.billmongan.herdrdroid

internal const val HOLD_MS = 10 * 60_000L

/** One visible step of a question. Keys are row ids, never positions in the pending list. */
internal data class TickState(
    val ticks: Map<String, Boolean>,
    val text: String? = null,
    val choice: String? = null,
)

internal class TickEdit<A>(
    val key: String, val action: A, val toggle: Boolean = false, val submit: Boolean = false,
    val text: String? = null,
) {
    fun applyTo(state: TickState): TickState = when {
        submit -> state
        text != null -> state.copy(text = text, ticks = if (key in state.ticks) state.ticks + (key to true) else state.ticks)
        toggle -> state.copy(ticks = state.ticks + (key to !state.ticks.getValue(key)))
        else -> state.copy(choice = key)
    }
}

/** Main-thread only. The sender calls write just before the answer key, after any suspending reads or arrows. */
internal class TickQueue<A>(
    initial: TickState, private val clock: () -> Long,
    private val changed: () -> Unit = {},
    private val send: suspend (edit: TickEdit<A>, expected: TickState, write: () -> Boolean) -> TickState?,
) {
    var read = initial
        private set
    private val edits = mutableListOf<TickEdit<A>>()
    val pending: List<TickEdit<A>> get() = edits
    val wanted get() = edits.fold(read) { state, edit -> edit.applyTo(state) }
    var failure: List<TickEdit<A>>? = null
        private set
    private var writing: TickEdit<A>? = null
    val submitting get() = writing?.submit == true
    private var running = false

    fun add(edit: TickEdit<A>) {
        if (failure != null || writing?.submit == true) return
        // 2.3.24: a second tap on the pending Next or Submit does nothing. It neither cancels nor queues twice.
        if (edit.submit && edits.any { it.submit && it.key == edit.key }) return
        val old = edits.lastOrNull { it !== writing && it.key == edit.key }
        if (old != null) edits.remove(old)
        if (old == null || !edit.toggle && !edit.submit) {
            val submit = edits.indexOfFirst { it.submit }
            edits.add(if (submit < 0) edits.size else submit, edit)
        }
        changed()
    }

    /** The transport proved it rejected the command before writing anything. */
    fun refused(edit: TickEdit<A>) {
        if (writing === edit) {
            writing = null
            changed()
        }
    }

    fun stop() {
        if (edits.isEmpty()) return
        failure = edits.filterNot { it === writing && !it.toggle && it.text == null }
            .takeIf { it.isNotEmpty() }
        edits.clear()
        changed()
    }

    suspend fun drain() {
        if (running) return
        running = true
        try {
            while (edits.isNotEmpty()) {
                val edit = edits.first()
                val expected = edit.applyTo(read)
                val start = clock()
                val observed = send(edit, expected) {
                    if (edits.firstOrNull() !== edit || writing != null || clock() - start > HOLD_MS) false
                    else { writing = edit; true }
                }
                val sent = writing === edit
                writing = null
                if (edit !in edits || !sent && edits.firstOrNull() !== edit) continue
                if (observed != null) read = observed
                if (!sent || observed != expected) return stop()
                edits.remove(edit)
                changed()
            }
        } finally {
            writing = null
            running = false
        }
    }
}
