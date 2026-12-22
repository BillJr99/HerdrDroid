package com.billmongan.herdrdroid.herdr

/**
 * 2.2.33: the cards of the screens parsed last. The same screen is parsed by the stream, by the open pane's reads and by
 * drawing it; only the first time costs anything now. Memory only, forgotten when the app locks.
 */
internal object PromptMemo {
    private data class Key(val text: String, val blocked: Boolean, val agent: String?, val version: String?)
    private class Parsed(val prompt: Prompt?)

    private val held = object : LinkedHashMap<Key, Parsed>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Parsed>) = size > MAX
    }

    fun of(text: String, blocked: Boolean, agent: String?, version: String?, parse: () -> Prompt?): Prompt? {
        val key = Key(text, blocked, agent, version)
        synchronized(held) { held[key] }?.let { return it.prompt }
        return parse().also { synchronized(held) { held[key] = Parsed(it) } }
    }

    fun clear() = synchronized(held) { held.clear() }

    private const val MAX = 48
}
