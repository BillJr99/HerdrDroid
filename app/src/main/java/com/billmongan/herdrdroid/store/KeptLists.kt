package com.billmongan.herdrdroid.store

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf

/**
 * Lists kept on the phone by place, each read the first time it is asked for. [aside]: by [KeyWorker], so the main thread never
 * waits for the key store. Then a list is empty until it is read, and changes made before that are applied to what was read.
 * Nothing is written for a place that is not read yet, so an unread list is never replaced by an empty or shorter one.
 * [read] throws when it could not read; what is proven damaged it sets aside, and gives an empty list.
 */
internal class KeptLists<T>(
    private val read: (String) -> List<T>, private val write: (String, List<T>) -> Unit, private val aside: Boolean,
) {
    private class Place<T>(val shown: MutableState<List<T>>) {
        var read = false
        var reading = false
        val waiting = ArrayList<(List<T>) -> List<T>>()
    }
    private val places = HashMap<String, Place<T>>()

    private fun place(at: String): Place<T> {
        val p = places.getOrPut(at) { Place(mutableStateOf(emptyList())) }
        if (p.read || p.reading) return p
        p.reading = true
        fun came(got: Result<List<T>>) {
            p.reading = false
            // Locked, no answer or any other failure: it stays unread and is read again the next time it is asked for.
            val kept = got.getOrNull() ?: return
            p.read = true
            p.shown.value = p.waiting.fold(kept) { all, change -> change(all) }
            if (p.waiting.isNotEmpty()) store(at, p.shown.value)
            p.waiting.clear()
        }
        if (aside) KeyWorker.fetch({ read(at) }, ::came) else came(runCatching { read(at) })
        return p
    }

    private fun store(at: String, list: List<T>) { if (aside) KeyWorker.save { write(at, list) } else write(at, list) }

    fun of(at: String): List<T> = place(at).shown.value

    fun change(at: String, change: (List<T>) -> List<T>) {
        val p = place(at)
        p.shown.value = change(p.shown.value)
        if (p.read) store(at, p.shown.value) else p.waiting += change
    }
}
