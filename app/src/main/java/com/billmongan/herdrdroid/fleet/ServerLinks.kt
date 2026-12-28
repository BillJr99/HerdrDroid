package com.billmongan.herdrdroid.fleet

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.UsagePolls
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The main thread owns this table. Each use acquires before the old owner releases. */
internal class ServerLinks(
    private val scope: CoroutineScope,
    private val parkDelayMs: (Server) -> Long = { DEFAULT_PARK_MS },
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    // Keep timing across reconnects. The report contents belong to the connection that read them.
    private val usage = mutableMapOf<String, UsagePolls>()
    private val entries = mutableMapOf<String, Entry>()

    companion object {
        const val DEFAULT_PARK_MS = 5 * 60_000L
        const val EXTENDED_PARK_MS = 30 * 60_000L
    }

    internal class Entry(var server: Server, val ssh: HerdrSsh) {
        var client: Herdr? = null
        var users = 0
        var parked: Job? = null
        var parkedAt = 0L
        fun matches(s: Server) = with(server) {
            id == s.id && host == s.host && port == s.port && user == s.user && fingerprint == s.fingerprint &&
                useKey == s.useKey && keyKind == s.keyKind && keyCipher == s.keyCipher && keyPassCipher == s.keyPassCipher &&
                passwordCipher == s.passwordCipher && wsUrl == s.wsUrl && biometric == s.biometric &&
                backend == s.backend && herdrPath == s.herdrPath
        }
    }

    internal inner class Lease(private val entry: Entry) {
        val ssh get() = entry.ssh
        val current get() = entries[entry.server.id] === entry && !ssh.isClosed
        var client: Herdr?
            get() = entry.client
            set(value) {
                if (value != null) value.usagePolls = usage.getOrPut(entry.server.id) { value.usagePolls }
                entry.client = value
            }
        private var released = false

        fun remembered(saved: Server) {
            if (current) entry.server = saved
        }

        fun release(park: Boolean = true) {
            if (released) return
            released = true
            if (--entry.users != 0 || !current) return
            if (!park) retire(entry)
            else {
                entry.parkedAt = clock()
                parkFor(entry, parkDelayMs(entry.server))
            }
        }
    }

    private fun parkFor(entry: Entry, remaining: Long) {
        entry.parked?.cancel()
        entry.parked = scope.launch {
            delay(remaining)
            if (entry.users == 0 && entries[entry.server.id] === entry) retire(entry)
        }
    }

    fun shortenParked() {
        val now = clock()
        for (entry in entries.values.toList()) {
            if (entry.users == 0) parkFor(entry, DEFAULT_PARK_MS - (now - entry.parkedAt))
        }
    }

    fun acquire(server: Server, create: () -> HerdrSsh): Lease {
        val old = entries[server.id]
        if (old != null && (!old.matches(server) || old.ssh.isClosed)) retire(old)
        val entry = entries.getOrPut(server.id) { Entry(server, create()) }
        entry.parked?.cancel()
        entry.parked = null
        entry.users++
        return Lease(entry)
    }

    fun reload(servers: List<Server>, previous: List<Server>? = null) {
        usage.keys.removeAll { id -> servers.none { it.id == id } && (previous == null || previous.any { it.id == id }) }
        for (entry in entries.values.toList()) {
            val id = entry.server.id
            if (servers.none(entry::matches) && (previous == null || previous.any { it.id == id } || servers.any { it.id == id }))
                retire(entry)
        }
    }

    fun clearSmallPackets() = entries.values.forEach { it.ssh.clearSmallPackets() }

    /** Closes idle parked links (no active users); connections currently in use stay open. */
    fun retireParked() {
        for (entry in entries.values.toList()) {
            if (entry.users == 0) retire(entry)
        }
    }

    private fun retire(entry: Entry) {
        entries.remove(entry.server.id, entry)
        entry.parked?.cancel()
        entry.ssh.closeAfterSends()
    }
}
