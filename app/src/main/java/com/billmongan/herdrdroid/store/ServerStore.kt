package com.billmongan.herdrdroid.store

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.refill
import com.billmongan.herdrdroid.herdr.UseSettings
import com.billmongan.herdrdroid.ssh.SmallPackets
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One herdr server the user has added. Nothing here has a built-in default. */
data class Server(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int,
    val user: String,
    val herdrPath: String,
    /** "SHA256:..." once the user has confirmed the host key; null before the first connection. */
    val fingerprint: String? = null,
    /** The password, encrypted with a key held in the Android Keystore; null if not saved. */
    val passwordCipher: String? = null,
    val biometric: Boolean = false,
    /** Sign in with a key first; when off, the key is never offered to this server. */
    val useKey: Boolean = false,
    /** "keystore" for a key made on this phone, "imported" for a key file, or null for none. */
    val keyKind: String? = null,
    /** The imported key file and its passphrase, encrypted the same way as the password. */
    val keyCipher: String? = null,
    val keyPassCipher: String? = null,
    /** Text size for the agent screen, set by pinching. */
    val textSize: Float = 12.5f,
    /**
     * "wss://..." when SSH goes over a WebSocket instead of a TCP connection to [host]:[port].
     * Such a server signs in with its key only and is never held open in the background.
     */
    val wsUrl: String? = null,
    /** "tui" (herdr), "core" (herdr-core), or null to use whichever is running. */
    val backend: String? = null,
    /** Legacy direct TCP setting, retained for the one-time learned MSS migration. */
    val smallPackets: Boolean = false,
    /** The MSS for [smallPackets], kept within [com.billmongan.herdrdroid.ssh.SmallPackets.MIN]..MAX. */
    val mss: Int = com.billmongan.herdrdroid.ssh.SmallPackets.DEFAULT,
    val paneQuotaCommand: String? = null,
    /**
     * The id of another saved server whose agent accounts this one shares ("Same accounts as"),
     * or null for this server's own accounts. Only the linked server's own readings are used,
     * never a server it shares with, and a link to a server that is gone is treated as none.
     */
    val sameAccountsAs: String? = null,
) {
    val overWebSocket: Boolean get() = !wsUrl.isNullOrBlank()
    /** Legacy explicit MSS for migration. WebSocket connections have no TCP MSS choice here. */
    val smallPacketsMss: Int? get() = if (smallPackets && !overWebSocket) com.billmongan.herdrdroid.ssh.SmallPackets.clamp(mss) else null
    /** For the phone user only: falls back to the account and host. Text agents receive uses [agentServerLabel]. */
    val label: String get() = name.ifBlank { "$user@$host" }
    val keystoreAlias: String get() = "herdrdroid_ssh_$id"
    val hasKey: Boolean get() = keyKind == "keystore" || (keyKind == "imported" && keyCipher != null)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("host", host).put("port", port)
        .put("user", user).put("herdrPath", herdrPath)
        .put("fingerprint", fingerprint ?: JSONObject.NULL)
        .put("passwordCipher", passwordCipher ?: JSONObject.NULL)
        .put("biometric", biometric)
        .put("useKey", useKey)
        .put("keyKind", keyKind ?: JSONObject.NULL)
        .put("keyCipher", keyCipher ?: JSONObject.NULL)
        .put("keyPassCipher", keyPassCipher ?: JSONObject.NULL)
        .put("textSize", textSize.toDouble())
        .put("wsUrl", wsUrl ?: JSONObject.NULL)
        .put("backend", backend ?: JSONObject.NULL)
        .put("smallPackets", smallPackets)
        .put("mss", mss)
        .put("paneQuotaCommand", paneQuotaCommand ?: JSONObject.NULL)
        .put("sameAccountsAs", sameAccountsAs ?: JSONObject.NULL)

    companion object {
        private fun JSONObject.str(k: String) = optString(k).takeIf { !isNull(k) && it.isNotBlank() }

        fun fromJson(o: JSONObject) = Server(
            id = o.getString("id"),
            name = o.optString("name"),
            host = o.getString("host"),
            port = o.getInt("port"),
            user = o.getString("user"),
            herdrPath = o.optString("herdrPath", "herdr"),
            fingerprint = o.str("fingerprint"),
            passwordCipher = o.str("passwordCipher"),
            biometric = o.optBoolean("biometric", false),
            useKey = o.optBoolean("useKey", false),
            keyKind = o.str("keyKind"),
            keyCipher = o.str("keyCipher"),
            keyPassCipher = o.str("keyPassCipher"),
            textSize = o.optDouble("textSize", 12.5).toFloat(),
            wsUrl = o.str("wsUrl"),
            backend = o.str("backend"),
            smallPackets = o.optBoolean("smallPackets", false),
            paneQuotaCommand = (o.opt("paneQuotaCommand") as? String)?.takeUnless(String::isBlank),
            sameAccountsAs = (o.opt("sameAccountsAs") as? String)?.takeUnless(String::isBlank),
            mss = com.billmongan.herdrdroid.ssh.SmallPackets.clamp(o.optInt("mss", com.billmongan.herdrdroid.ssh.SmallPackets.DEFAULT)),
        )
    }
}

class ServerStore(context: Context) {
    private val prefs = context.getSharedPreferences("servers", Context.MODE_PRIVATE)

    fun all(): List<Server> {
        val raw = prefs.getString("list", "[]") ?: "[]"
        val arr = JSONArray(raw)
        return (0 until arr.length()).map { Server.fromJson(arr.getJSONObject(it)) }.also { all ->
            com.billmongan.herdrdroid.ui.TextQuestion.readers = all.mapTo(HashSet()) { it.user.lowercase() }
        }
    }

    fun get(id: String): Server? = all().firstOrNull { it.id == id }

    /**
     * Saves [server], on disk before it returns. 2.3.5: this uses no key and waits for no vault lock, so it may run on the
     * main thread. Every change reads the list, changes it and writes it under one lock of the whole process ([writing]),
     * so no two writers lose each other's record. A migration pass is such a writer too ([saveResealed]).
     */
    fun save(server: Server) = synchronized(writing) {
        val old = get(server.id)
        // A record still holding a secret sealed the old way never overwrites one already re-sealed
        // (1.3.2, from a code review: the app's copy of a server from before the migration, saved
        // again, put back a secret whose key the migration then deleted). A different secret the
        // user typed while the migration is unfinished is kept, and the next pass re-seals it.
        // No two seals are alike, so a stale copy is known by the very text that was re-sealed.
        val pairs = JSONObject(prefs.getString(RESEALED, null) ?: "{}")
        write(all().filterNot { it.id == server.id } + keepResealed(server, old, prefs.getBoolean(OLD_KEYS_GONE, false)) { a, b -> pairs.optString(a) == b })
    }

    /** One record of a migration pass, [from] as the pass read it. A secret or a whole server that changed or went since stays as it is now. */
    internal fun saveResealed(from: Server, to: Server) = synchronized(writing) {
        val now = get(from.id) ?: return@synchronized
        val pairs = JSONObject(prefs.getString(RESEALED, null) ?: "{}")
        fun take(stored: String?, was: String?, new: String?): String? {
            if (was == null || new == null || was == new) return stored
            pairs.put(was, new)
            return if (stored == was) new else stored
        }
        val next = now.copy(
            passwordCipher = take(now.passwordCipher, from.passwordCipher, to.passwordCipher),
            keyCipher = take(now.keyCipher, from.keyCipher, to.keyCipher),
            keyPassCipher = take(now.keyPassCipher, from.keyPassCipher, to.keyPassCipher),
        )
        check(prefs.edit().putString(RESEALED, pairs.toString()).commit()) { "the disk took no record" }
        write(all().map { if (it.id == next.id) next else it })
    }

    /** Before the old keys go: false, and they stay, when a secret under them was saved after the pass had [seen] all. */
    internal fun retireOldKeys(seen: List<Server>): Boolean = synchronized(writing) {
        fun old(all: List<Server>) = all.flatMap { listOfNotNull(it.passwordCipher, it.keyCipher, it.keyPassCipher) }.filterNot { it.startsWith(Vaults.PW_PREFIX) }.toSet()
        (old(seen).containsAll(old(all()))) && prefs.edit().putBoolean(OLD_KEYS_GONE, true).remove(RESEALED).commit()
    }

    fun delete(id: String) = synchronized(writing) { write(all().filterNot { it.id == id }) }

    private fun write(list: List<Server>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("list", arr.toString()).commit()
    }

    private companion object {
        val writing = Any()
        /** The old seal of each secret that a pass re-sealed, and its new one, until the old keys are gone. */
        const val RESEALED = "resealed"
        const val OLD_KEYS_GONE = "oldKeysGone"
    }
}

/**
 * [incoming] with each secret the store already holds re-sealed ("v2:") kept over one sealed the old
 * way (1.3.2): a copy of a server from before the migration, saved again, must not put back a secret
 * whose key the migration deletes. Once the old keys are gone ([oldKeysGone]) an old-way secret can
 * only be such a stale copy. Before that, the stored one is kept only when [same] says both hold the
 * same secret; a different one the user just typed wins, and the next migration pass re-seals it.
 * A secret typed after the migration is "v2:" itself, and clearing one (null) is kept.
 */
fun keepResealed(incoming: Server, stored: Server?, oldKeysGone: Boolean = true, same: (String, String) -> Boolean = { _, _ -> true }): Server {
    if (stored == null) return incoming
    fun keep(new: String?, old: String?) =
        if (new != null && old != null && !new.startsWith(Vaults.PW_PREFIX) && old.startsWith(Vaults.PW_PREFIX) && (oldKeysGone || same(new, old))) old else new
    return incoming.copy(
        passwordCipher = keep(incoming.passwordCipher, stored.passwordCipher),
        keyCipher = keep(incoming.keyCipher, stored.keyCipher),
        keyPassCipher = keep(incoming.keyPassCipher, stored.keyPassCipher),
    )
}

/** App-wide choices, and the last usage reading for each agent on each server. */
class AppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)

    // 2.3.1: the tool names that could be typed are gone, so an old one must not stay behind.
    init { if (prefs.contains("toolNames")) prefs.edit().remove("toolNames").apply() }

    var agentMessagingEnabled: Boolean
        get() = prefs.getBoolean("agentMessagingEnabled", false)
        set(v) = prefs.edit().putBoolean("agentMessagingEnabled", v).apply()

    private companion object {
        const val SMALL_PACKETS_MIGRATED = "learnedSmallPacketsMigrated"
        const val ALL_NETWORKS = "*"
        // Retry normal packets seven days after a failure or legacy seed, even if every interim
        // connection on this path succeeded with smaller packets.
        const val SMALL_PACKETS_TTL_MS = 7 * 24 * 60 * 60 * 1000L
    }

    /** Seed once, with the migration marker and all entries written in the same preferences edit. */
    fun migrateSmallPackets(servers: List<Server>, now: Long) {
        synchronized(prefs) {
            if (prefs.getBoolean(SMALL_PACKETS_MIGRATED, false)) return
            val vpn = prefs.getBoolean("smallPacketsOnVpn", false)
            val cellular = prefs.getBoolean("smallPacketsOnCellular", false)
            val wifi = prefs.getBoolean("smallPacketsOnWifi", false)
            val networks = buildList {
                if (vpn) add("vpn")
                if (cellular) add("cellular")
                if (vpn || cellular) add("vpn-cellular")
                if (wifi) add("wifi")
            }
            val edit = prefs.edit()
            for (server in servers) {
                if (server.overWebSocket) continue
                val explicit = server.smallPacketsMss
                if (explicit != null) {
                    edit.putString(smallPacketKey(server.id, ALL_NETWORKS), "$explicit:$now")
                } else {
                    for (network in networks) {
                        edit.putString(smallPacketKey(server.id, network), "${SmallPackets.DEFAULT}:$now")
                    }
                }
            }
            edit.putBoolean(SMALL_PACKETS_MIGRATED, true).apply()
        }
    }

    fun rememberSmallPackets(serverId: String, network: String, mss: Int, now: Long) {
        synchronized(prefs) {
            prefs.edit().putString(smallPacketKey(serverId, network), "${SmallPackets.clamp(mss)}:$now").apply()
        }
    }

    fun learnedSmallPacketMss(serverId: String, network: String, now: Long): Int? =
        synchronized(prefs) {
            readSmallPacketMss(smallPacketKey(serverId, network), now)
                ?: readSmallPacketMss(smallPacketKey(serverId, ALL_NETWORKS), now)
        }

    private fun readSmallPacketMss(key: String, now: Long): Int? {
        val entry = prefs.getString(key, null) ?: return null
        val learnedAt = entry.substringAfter(':', "").toLongOrNull()
        val mss = entry.substringBefore(':').toIntOrNull()
        if (mss != null && learnedAt != null && learnedAt <= now && now - learnedAt < SMALL_PACKETS_TTL_MS) {
            return SmallPackets.clamp(mss)
        }
        prefs.edit().remove(key).apply()
        return null
    }

    private fun smallPacketKey(serverId: String, network: String) = "learnedSmallPackets:$network:$serverId"

    /** 2.1.4: tell agents about cross-server messaging. On by default with the feature; the user can turn it off. */
    var crossServerNotice: Boolean
        get() = prefs.getBoolean("crossServerNotice", true)
        set(v) = prefs.edit().putBoolean("crossServerNotice", v).apply()

    /** 2.2.19: "Ask before delivering agent messages", off by default (agent messages go without a Yes/No question). */
    var askBeforeAgentMessages: Boolean
        get() = prefs.getBoolean("askBeforeAgentMessages", false)
        set(v) = prefs.edit().putBoolean("askBeforeAgentMessages", v).apply()

    /** Whether [askBeforeAgentMessages] was ever chosen, or its default told (the banner in the app). */
    val askBeforeAgentMessagesChosen: Boolean get() = prefs.contains("askBeforeAgentMessages")

    /** 2.1.4: agents at or above this percent of their known quota are not told yet (100: never skip). */
    var crossServerNoticeQuota: Int
        get() = prefs.getInt("crossServerNoticeQuota", 95)
        set(v) = prefs.edit().putInt("crossServerNoticeQuota", v).apply()

    /** 2.3.4: the servers whose coordinator is asked only when it is idle. One that was switched off before stays off. */
    var coordinatorAdviceIdle: Set<String>
        get() = prefs.getStringSet("coordinatorAdviceIdle", null)?.toSet().orEmpty()
        set(v) = prefs.edit().putStringSet("coordinatorAdviceIdle", v).apply()

    var coordinatorAdviceOff: Set<String>
        get() = prefs.getStringSet("coordinatorAdviceOff", null)?.toSet().orEmpty()
        set(v) = prefs.edit().putStringSet("coordinatorAdviceOff", v).apply()

    /** 2.3.10: the servers that may answer ordinary questions automatically. Both start off. */
    fun autoMinutes(server: String) = prefs.getInt("autoMinutes:$server", 10).coerceIn(1, 1440)
    fun setAutoMinutes(server: String, minutes: Int) {
        require(minutes in 1..1440)
        prefs.edit().putInt("autoMinutes:$server", minutes).apply()
    }

    fun autoIds(server: String, kind: String): Set<String> =
        prefs.getStringSet("automatic:$kind:$server", null)?.toSet().orEmpty()

    fun saveAutoIds(server: String, kind: String, ids: Set<String>) {
        prefs.edit().putStringSet("automatic:$kind:$server", ids).apply()
    }

    var autoAnswerQuestions: Set<String>
        get() = prefs.getStringSet("autoAnswerQuestions", null)?.toSet().orEmpty()
        set(v) = prefs.edit().putStringSet("autoAnswerQuestions", v).apply()

    /** 2.3.10: the servers that may approve commands automatically. Both start off. */
    var autoAnswerApprovals: Set<String>
        get() = prefs.getStringSet("autoAnswerApprovals", null)?.toSet().orEmpty()
        set(v) = prefs.edit().putStringSet("autoAnswerApprovals", v).apply()

    /**
     * 2.3.6: [server]'s private names and panes, as the app last read them. The server's file is the source; this copy
     * keeps a later failed read from looking like an empty list.
     */
    fun privatePanesFor(server: String): String = prefs.getString("privatePanes:$server", "{}") ?: "{}"

    /** 2.3.6: keeps [server]'s copy of its list. */
    fun savePrivatePanes(server: String, json: String) {
        prefs.edit().putString("privatePanes:$server", json).apply()
    }

    /** 2.2.33: the servers whose agents are told how to ask questions and how approvals are answered. */
    var approvalNoticeServers: Set<String>
        get() = prefs.getStringSet("approvalNoticeServers", null)?.toSet().orEmpty()
        set(v) = prefs.edit().putStringSet("approvalNoticeServers", v).apply()

    /** 2.3.0: the servers where a command card offers "Run as me". None until the user turns it on. */
    var runAsMeServers: Set<String>
        get() = prefs.getStringSet("runAsMeServers", null)?.toSet().orEmpty()
        set(v) = prefs.edit().putStringSet("runAsMeServers", v).apply()

    /** 2.2.33: hours until a notice may be repeated in one session, 0 for once: messaging, and questions and approvals. */
    var crossServerNoticeHours: Int
        get() = prefs.getInt("crossServerNoticeHours", 0)
        set(v) = prefs.edit().putInt("crossServerNoticeHours", v).apply()
    var approvalNoticeHours: Int
        get() = prefs.getInt("approvalNoticeHours", 0)
        set(v) = prefs.edit().putInt("approvalNoticeHours", v).apply()

    /** 2.1.4: which notice each pane and agent session was sent, as JSON (see NoticeLedger). */
    var crossServerNoticeLedger: String
        get() = prefs.getString("crossServerNoticeLedger", "{}") ?: "{}"
        set(v) = prefs.edit().putString("crossServerNoticeLedger", v).apply()

    /** 2.1.5: the cross-server confirmation codes seen and spent, as JSON (see CrossServerCodeLedger). */
    var crossServerCodes: String
        get() = prefs.getString("crossServerCodes", "{}") ?: "{}"
        set(v) = prefs.edit().putString("crossServerCodes", v).apply()

    /** 2.2.19: the agent messages taken without asking lately ([com.billmongan.herdrdroid.herdr.RelayFloodLimit]). */
    var crossServerFlood: String
        get() = prefs.getString("crossServerFlood", "{}") ?: "{}"
        set(v) = prefs.edit().putString("crossServerFlood", v).apply()

    private val displayCurrency = androidx.compose.runtime.mutableStateOf(prefs.getString("displayCurrency", "USD") ?: "USD")
    var currencyCode: String
        get() = displayCurrency.value
        set(value) {
            require(java.util.Currency.getInstance(value).defaultFractionDigits >= 0)
            displayCurrency.value = value
            prefs.edit().putString("displayCurrency", value).apply()
        }

    private val overrides = androidx.compose.runtime.mutableStateMapOf<String, String>()
    fun manualRate(from: String, to: String): String {
        val key = "fx.$from.$to"
        return overrides[key] ?: prefs.getString(key, "").orEmpty()
    }
    fun setManualRate(from: String, to: String, value: String) {
        val key = "fx.$from.$to"
        overrides[key] = value
        prefs.edit().putString(key, value).apply()
    }

    val rateTable: String get() = prefs.getString("ecbTable", "").orEmpty()
    val rateCheckedAt: Long get() = prefs.getLong("ecbChecked", 0L)
    fun saveRates(xml: String) {
        prefs.edit().putString("ecbTable", xml).putLong("ecbChecked", System.currentTimeMillis()).apply()
    }

    private val dateOrder = androidx.compose.runtime.mutableStateOf(prefs.getBoolean("dayFirst", false))
    var dayFirst: Boolean
        get() = dateOrder.value
        set(value) {
            dateOrder.value = value
            prefs.edit().putBoolean("dayFirst", value).apply()
        }

    private val quotaTime = androidx.compose.runtime.mutableStateOf(prefs.getBoolean("quotaClock24", false))
    var quotaClock24: Boolean
        get() = quotaTime.value
        set(value) {
            quotaTime.value = value
            prefs.edit().putBoolean("quotaClock24", value).apply()
        }

    var theme: String
        get() = prefs.getString("theme", "SYSTEM") ?: "SYSTEM"
        set(v) = prefs.edit().putString("theme", v).apply()

    var readingFont: String
        get() = prefs.getString("readingFont", "SANS") ?: "SANS"
        set(v) = prefs.edit().putString("readingFont", v).apply()

    var showKeys: Boolean
        get() = prefs.getBoolean("showKeys", false)
        set(v) = prefs.edit().putBoolean("showKeys", v).apply()

    var showQuotas: Boolean
        get() = prefs.getBoolean("showQuotas", true)
        set(v) = prefs.edit().putBoolean("showQuotas", v).apply()

    /** Alerts when an agent needs you or finishes, with a background "Watching" service. */
    var watching: Boolean
        get() = prefs.getBoolean("watching", false)
        set(v) = prefs.edit().putBoolean("watching", v).apply()

    /** 2.3.1: the answered questions ([com.billmongan.herdrdroid.herdr.AnswerLog]) and the reminders, both as JSON. */
    var answerLog: String
        get() = prefs.getString("answerLog", "") ?: ""
        set(v) = prefs.edit().putString("answerLog", v).apply()

    var reminders: String
        get() = prefs.getString("reminders", "") ?: ""
        set(v) = prefs.edit().putString("reminders", v).apply()

    /** 2.2.33: quiet hours, as [com.billmongan.herdrdroid.notify.QuietHours] saves them; empty until they are set. */
    var quietHours: String
        get() = prefs.getString("quietHours", "") ?: ""
        set(v) = prefs.edit().putString("quietHours", v).apply()

    /** 2.2.33: the lines of the quiet summary notification, as JSON. */
    var quietLines: String
        get() = prefs.getString("quietLines", "[]") ?: "[]"
        set(v) = prefs.edit().putString("quietLines", v).apply()

    /** 2.2.33: what the app saw since you left it ([com.billmongan.herdrdroid.away.AwayLog]). */
    var awayLog: String
        get() = prefs.getString("awayLog", "") ?: ""
        set(v) = prefs.edit().putString("awayLog", v).apply()

    /** 2.3.0: the "While you were away" summary last opened, by when you left. */
    var awaySeen: Long
        get() = prefs.getLong("awaySeen", 0)
        set(v) = prefs.edit().putLong("awaySeen", v).apply()

    /** 2.2.33: the "While you were away" summary, until the next one. */
    var awayCard: String
        get() = prefs.getString("awayCard", "") ?: ""
        set(v) = prefs.edit().putString("awayCard", v).apply()

    /** 2.3.2, the Summary page ([com.billmongan.herdrdroid.away.Away]): its finishes, when they were marked as read, and each server's last list. */
    var summaryDone: String
        get() = prefs.getString("summaryDone", "") ?: ""
        set(v) = prefs.edit().putString("summaryDone", v).apply()

    var summaryRead: Long
        get() = prefs.getLong("summaryRead", 0)
        set(v) = prefs.edit().putLong("summaryRead", v).apply()

    var summaryNews: String
        get() = prefs.getString("summaryNews", "") ?: ""
        set(v) = prefs.edit().putString("summaryNews", v).apply()

    /** 2.3.2: the daily "Morning summary" notification ([com.billmongan.herdrdroid.notify.MorningSummary]). */
    var morningOn: Boolean
        get() = prefs.getBoolean("morningOn", false)
        set(v) = prefs.edit().putBoolean("morningOn", v).apply()

    /** The minute of the day it comes. */
    var morningAt: Int
        get() = prefs.getInt("morningAt", 7 * 60)
        set(v) = prefs.edit().putInt("morningAt", v).apply()

    var morningCounts: String
        get() = prefs.getString("morningCounts", "") ?: ""
        set(v) = prefs.edit().putString("morningCounts", v).apply()

    /** When the alarm that is set should go off; 0 for none. */
    var morningDue: Long
        get() = prefs.getLong("morningDue", 0)
        set(v) = prefs.edit().putLong("morningDue", v).apply()

    /** The day it last came, so it comes once a day. */
    var morningSent: String
        get() = prefs.getString("morningSent", "") ?: ""
        set(v) = prefs.edit().putString("morningSent", v).apply()

    /** 2.2.33: the agents whose next finished turn alerts ([com.billmongan.herdrdroid.Follows]). */
    var followed: Set<String>
        get() = prefs.getStringSet("followed", null)?.toSet().orEmpty()
        set(v) = prefs.edit().putStringSet("followed", v).apply()

    /** 2.2.33: the last question put away in each pane's chat, as marks that hold no words ([com.billmongan.herdrdroid.ProseQuestions]). */
    var dismissedQuestions: Set<String>
        get() = prefs.getStringSet("dismissedQuestions", null)?.toSet().orEmpty()
        set(v) = prefs.edit().putStringSet("dismissedQuestions", v).apply()

    /** 2.3.2: the per task quota limits, by "server|pane" ([com.billmongan.herdrdroid.herdr.TaskBudget.parse]). */
    var taskBudgets: String
        get() = prefs.getString("taskBudgets", "{}") ?: "{}"
        set(v) = prefs.edit().putString("taskBudgets", v).apply()

    /** 2.2.32: keep the open server's SSH link up behind. Until it is chosen it follows [watching], whose service runs anyway. */
    var keepConnected: Boolean
        get() = prefs.getBoolean("keepConnected", watching)
        set(v) = prefs.edit().putBoolean("keepConnected", v).apply()

    /** Also watch the other saved servers that can sign in without a prompt. */
    var watchOthers: Boolean
        get() = prefs.getBoolean("watchOthers", true)
        set(v) = prefs.edit().putBoolean("watchOthers", v).apply()

    /** 2.3.1: the version this install first ran, so a first install never offers What's new. */
    var whatsNewFirstVersion: String?
        get() = prefs.getString("whatsNewFirstVersion", null)
        set(v) = prefs.edit().putString("whatsNewFirstVersion", v).apply()

    /** 2.3.1: versions whose What's new line the user has seen. */
    var whatsNewSeen: Set<String>
        get() = prefs.getStringSet("whatsNewSeen", emptySet()) ?: emptySet()
        set(v) = prefs.edit().putStringSet("whatsNewSeen", v).apply()

    /** Models seen in each agent's panes, newest first: {"claude": ["claude-opus-5-5", ...]}. */
    var seenModels: String
        get() = prefs.getString("seenModels", "{}") ?: "{}"
        set(v) = prefs.edit().putString("seenModels", v).apply()

    private fun optionalString(key: String, default: String? = null): String? = try {
        prefs.getString(key, default)
    } catch (_: ClassCastException) {
        null
    }

    /** 2.2.32: "server|pane" of the panes the user switched to the Terminal view. */
    var terminalPanes: Set<String>
        get() = prefs.getStringSet("terminalPanes", null)?.toSet().orEmpty()
        set(v) = prefs.edit().putStringSet("terminalPanes", v).apply()

    /** 2.2.32: the sessions each pane was seen in, by "server|pane" (see SessionChain). */
    var paneSessions: String
        get() = prefs.getString("paneSessions", "{}") ?: "{}"
        set(v) = prefs.edit().putString("paneSessions", v).apply()

    /** The last agent opened, "serverId|paneId", which the app opens again at startup. */
    var lastAgent: String?
        get() = optionalString("lastAgent", "")
        set(v) = prefs.edit().putString("lastAgent", v).apply()

    /** Pinned sessions ([Pins]), one per line, in the order pinned. */
    var pinnedSessions: String
        get() = prefs.getString("pinnedSessions", "") ?: ""
        set(v) = prefs.edit().putString("pinnedSessions", v).apply()

    /** The servers whose "Temporary" line is open. */
    var openTemporary: Set<String>
        get() = prefs.getStringSet("openTemporary", null).orEmpty()
        set(v) = prefs.edit().putStringSet("openTemporary", v).apply()

    /** The last message read in each chat ([com.billmongan.herdrdroid.transcript.ReadMarks]). */
    var readMarks: String
        get() = prefs.getString("readMarks", "") ?: ""
        set(v) = prefs.edit().putString("readMarks", v).apply()

    /** When each pane turned done and when it was last open in the app: {"done": {...}, "seen": {...}}. */
    var seenPanes: String
        get() = prefs.getString("seenPanes", "{}") ?: "{}"
        set(v) = prefs.edit().putString("seenPanes", v).apply()

    /** 2.2.17 timed default: pick a reversible recommended option after the wait, unless vetoed. Off by default. */
    var timedDefaultEnabled: Boolean
        get() = prefs.getBoolean("timedDefaultEnabled", false)
        set(v) = prefs.edit().putBoolean("timedDefaultEnabled", v).apply()

    /** Minutes a reversible recommended option waits before the timed default picks it. */
    var timedDefaultMinutes: Long
        get() = prefs.getLong("timedDefaultMinutes", 10L)
        set(v) = prefs.edit().putLong("timedDefaultMinutes", v).apply()

    /** Alerts when a usage limit passes 80% or 95%, and when it resets. */
    var alertUsage: Boolean
        get() = prefs.getBoolean("alertUsage", true)
        set(v) = prefs.edit().putBoolean("alertUsage", v).apply()

    /** "Done" alerts too, not only "needs you". */
    var alertDone: Boolean
        get() = prefs.getBoolean("alertDone", true)
        set(v) = prefs.edit().putBoolean("alertDone", v).apply()


    /**
     * Ask for the fingerprint (or screen lock) when the app opens. Unset at first: then it is on
     * when any server used the old per-server fingerprint setting.
     */
    var appLock: Boolean?
        get() = if (prefs.contains("appLock")) prefs.getBoolean("appLock", false) else null
        set(v) { if (v == null) prefs.edit().remove("appLock").apply() else prefs.edit().putBoolean("appLock", v).apply() }

    var lightPalette: String
        get() = prefs.getString("lightPalette", "STANDARD") ?: "STANDARD"
        set(v) = prefs.edit().putString("lightPalette", v).apply()

    /** The saved messages ([com.billmongan.herdrdroid.SavedMessages]), as a JSON array; entries from before 2.2.33 hold only name and text. */
    var snippets: String
        get() = prefs.getString("snippets", "[]") ?: "[]"
        set(v) = prefs.edit().putString("snippets", v).apply()

    /** Usage readings over time, per server and agent, as JSON (kept for the charts). */
    var quotaHistory: String
        get() = prefs.getString("quotaHistory", "{}") ?: "{}"
        set(v) = prefs.edit().putString("quotaHistory", v).apply()

    /**
     * 2.3.24: every reset the app has seen for each server, agent and usage window, as JSON. Pace uses the
     * distance between two of them when neither the provider nor the label names the window length.
     */
    var quotaResets: String
        get() = prefs.getString("quotaResets", "{}") ?: "{}"
        set(v) = prefs.edit().putString("quotaResets", v).apply()

    /**
     * 2.3.24: month-default pace switched off for a server, agent and window because the calendar boundary was
     * not a reset (a reading rose across it, or a first reading was already most used). Kept until a provider
     * reset or a refill is seen.
     */
    var quotaMonths: String
        get() = prefs.getString("quotaMonths", "{}") ?: "{}"
        set(v) = prefs.edit().putString("quotaMonths", v).apply()

    /**
     * Usage dialogs the app opened and hasn't yet confirmed closed (2.1.4), as a JSON array of
     * {server, pane, agent, at, failures}: kept so that after the app is closed or killed the next
     * check or send closes it first.
     */
    var usageLeftOpen: String
        get() = prefs.getString("usageLeftOpen", "[]") ?: "[]"
        set(v) = prefs.edit().putString("usageLeftOpen", v).apply()

    /** What the home-screen widget shows, written whenever the app reads its agents. */
    var widgetState: String
        get() = prefs.getString("widgetState", "{}") ?: "{}"
        set(v) = prefs.edit().putString("widgetState", v).apply()

    var darkPalette: String
        get() = prefs.getString("darkPalette", "STANDARD") ?: "STANDARD"
        set(v) = prefs.edit().putString("darkPalette", v).apply()

    // Pre-2.3.13 charts stored real percentages by server, provider and label, without a reset marker.
    private fun lastRefill(points: JSONArray?, label: String, at: Long): Long? {
        if (points == null) return null
        var later: Double? = null
        var time = 0L
        for (i in points.length() - 1 downTo 0) {
            val point = points.optJSONObject(i) ?: continue
            val stamp = point.optLong("at")
            if (stamp !in 1L..at || (time > 0 && stamp >= time)) continue
            val used = point.optJSONObject("used")?.optDouble(label)?.takeIf { it in 0.0..100.0 } ?: continue
            if (later != null && refill(used, later)) return time
            later = used
            time = stamp
        }
        return null
    }

    fun quotas(serverId: String): Map<String, QuotaReading> {
        val raw = optionalString("quota_$serverId") ?: return emptyMap()
        val history by lazy { runCatching { JSONObject(quotaHistory) }.getOrNull() }
        return runCatching {
            val o = JSONObject(raw)
            o.keys().asSequence().associateWith { agent ->
                val r = o.getJSONObject(agent)
                val items = r.getJSONArray("items")
                QuotaReading(
                    at = r.getLong("at"),
                    estimated = r.optBoolean("estimated"),
                    items = (0 until items.length()).map { i ->
                        val it = items.getJSONObject(i)
                        QuotaItem(it.getString("label"), it.getDouble("used"), it.optString("reset").ifBlank { null }, it.optString("group").ifBlank { null },
                            estimated = it.optBoolean("estimated"),
                            realPercent = (it.opt("real") as? Number)?.toDouble(),
                            manual = it.optBoolean("manual"),
                            durationSeconds = it.optLong("duration").takeIf { seconds -> seconds > 0 },
                            observedReset = if (it.has("observedReset")) {
                                it.optLong("observedReset").takeIf { time -> time in 1L..r.getLong("at") }
                            } else lastRefill(history?.optJSONArray("$serverId|$agent"), it.getString("label"), r.getLong("at")),
                            pace = it.optJSONObject("pace")?.let { p ->
                                val start = p.optLong("start")
                                val end = p.optLong("end")
                                if (start in 1 until end) com.billmongan.herdrdroid.herdr.PaceWindow(
                                    start, end, p.optBoolean("estimated"),
                                ) else null
                            },
                        )
                    }
                )
            }
        }.getOrDefault(emptyMap())
    }

    fun saveQuotas(serverId: String, readings: Map<String, QuotaReading>) {
        val o = JSONObject()
        readings.forEach { (agent, r) ->
            val items = JSONArray()
            r.items.forEach {
                items.put(JSONObject().put("label", it.label).put("used", it.usedPercent).put("reset", it.resets ?: "").put("group", it.group ?: "")
                    .put("estimated", it.estimated).put("real", it.realPercent).put("manual", it.manual)
                    .put("duration", it.durationSeconds).put("observedReset", it.observedReset ?: 0L)
                    .put("pace", it.pace?.let { p -> JSONObject().put("start", p.start).put("end", p.end).put("estimated", p.estimated) }))
            }
            o.put(agent, JSONObject().put("at", r.at).put("estimated", r.estimated).put("items", items))
        }
        prefs.edit().putString("quota_$serverId", o.toString()).apply()
    }

    /** 2.3.1: the limits and prices the user set for [serverId]'s OpenCode ([UseSettings]). No secrets. */
    fun useSettings(serverId: String): UseSettings = UseSettings.parse(optionalString("use_$serverId").orEmpty())

    /** Null forgets them, with the server. */
    fun saveUseSettings(serverId: String, settings: UseSettings?) =
        prefs.edit().apply { if (settings == null) remove("use_$serverId") else putString("use_$serverId", settings.toJson()) }.apply()

    fun forgetQuotas(serverId: String) = prefs.edit().remove("quota_$serverId").apply()

    /** 2.3.6: last detected backend metadata for [serverId] (no secrets), to skip probes on reconnect. */
    fun rememberedBackend(serverId: String): String? = optionalString("backend_$serverId")

    fun saveRememberedBackend(serverId: String, json: String?) =
        prefs.edit().apply { if (json == null) remove("backend_$serverId") else putString("backend_$serverId", json) }.apply()
}

/**
 * The phone's saved secrets behind a fingerprint (1.3.1, the user: "Fingerprint: yes, with a 4-hour
 * window"). Saved passwords, imported key files with their passphrases, and the chats and question
 * history kept on the phone are sealed with AES-GCM keys in the Android Keystore that can only be
 * used for [WINDOW_SECONDS] after the user proved who they are, with a strong biometric or the
 * screen lock (an app unlock through BiometricPrompt, or unlocking the phone itself).
 *
 * Migration from 1.3.0 and earlier, whose keys needed no authentication: data sealed with an old
 * key (no "v2:" prefix, no [CHAT_MAGIC] header) is still opened with it. After the first
 * authenticated unlock, [migrate] re-seals everything under the new keys, and only when every item
 * has been re-sealed are the old keys deleted, so nothing is lost if it stops half way. Until then
 * new data is sealed with the old key, so nothing needs a prompt before the user has unlocked once.
 * A phone with no secure screen lock can't hold such keys: it stays on the old ones.
 *
 * Used outside the window, the new keys refuse with [VaultLocked]: callers treat that as "locked"
 * (alerts say "Unlock HerdrDroid to read", chats are neither read nor deleted, and the app asks for
 * the fingerprint when it next opens), never as damaged data.
 */
object Vaults {
    /** 4 hours in the release build; 3 minutes in the debug build, for the emulator test (build.gradle.kts). */
    val WINDOW_SECONDS: Int = com.billmongan.herdrdroid.BuildConfig.VAULT_WINDOW_SECONDS
    const val PW_OLD = "herdrdroid_passwords"
    const val PW_NEW = "herdrdroid_passwords_v2"
    const val CH_OLD = "herdrdroid_chats"
    const val CH_NEW = "herdrdroid_chats_v2"
    /** The header of a chat file sealed with the new key. */
    val CHAT_MAGIC = byteArrayOf('H'.code.toByte(), 'D'.code.toByte(), 'v'.code.toByte(), '2'.code.toByte())
    const val PW_PREFIX = "v2:"

    /**
     * Every seal and open takes the read side; [migrate] takes the write side for its whole run
     * (1.3.2), so nothing is sealed under a key the migration is about to delete, and no file it
     * is re-sealing is written meanwhile. The key store is only asked by [KeyWorker] (2.3.5). The lock is taken here, by the
     * caller: work on that one thread never waits for a lock.
     */
    val lock = java.util.concurrent.locks.ReentrantReadWriteLock()
    fun <T> reading(block: () -> T): T { val l = lock.readLock(); l.lock(); try { return KeyWorker.call(block) } finally { l.unlock() } }

    /** Whether this phone has a key store at all. Every real one does; the unit tests' does not, unless they say so. */
    private val there: Boolean get() = thereForTest ?: hasStore
    private val hasStore by lazy { java.security.Security.getProvider("AndroidKeyStore") != null }
    @Volatile internal var thereForTest: Boolean? = null

    private fun ks() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    internal fun has(alias: String) = runCatching { ks().containsAlias(alias) }.getOrDefault(false)
    internal fun existing(alias: String): SecretKey? = runCatching { ks().getKey(alias, null) as? SecretKey }.getOrNull()

    /**
     * The 1.3.0 key (no authentication). Made only on a phone that never had the new keys (1.3.2,
     * from a code review: one minted after the migration deleted the old key sealed data under a
     * key nothing could find again). With a new key present, callers seal with it instead.
     */
    internal fun oldKey(alias: String, newAlias: String): SecretKey? = existing(alias) ?: if (has(newAlias)) null else
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }

    /** A key that needs the user: strong biometric or screen lock, valid [WINDOW_SECONDS] after it. */
    internal fun newKey(alias: String): SecretKey {
        existing(alias)?.let { return it }
        val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
            // A new fingerprint enrolled later must not make the saved passwords and chats unreadable.
            .setInvalidatedByBiometricEnrollment(false)
        if (Build.VERSION.SDK_INT >= 30) {
            b.setUserAuthenticationParameters(WINDOW_SECONDS, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION") b.setUserAuthenticationValidityDurationSeconds(WINDOW_SECONDS)
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run { init(b.build()); generateKey() }
    }

    /**
     * A new key Android has invalidated for good (the screen lock was removed): what it sealed can't
     * be opened again by anyone, so a fresh key replaces it for what is saved from now on (1.3.2).
     */
    internal fun renew(alias: String): SecretKey { runCatching { ks().deleteEntry(alias) }; return newKey(alias) }

    /** True once [migrate] finished: the new keys exist and the old ones are gone. Not for the main thread. */
    fun migrated(): Boolean = KeyWorker.call { has(PW_NEW) && has(CH_NEW) && !has(PW_OLD) && !has(CH_OLD) }

    /** True when data still needs re-sealing under the new keys (and the phone can hold them). */
    fun migrationPending(ctx: Context): Boolean = deviceSecure(ctx) && !migrated()

    fun deviceSecure(ctx: Context): Boolean =
        runCatching { (ctx.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isDeviceSecure }.getOrDefault(false)

    /** What the key store said of the lock at [at] (the clock that counts sleep). [unmigrated]: [migrated] was false. */
    private class Look(val locked: Boolean, val unmigrated: Boolean, val at: Long)
    private var last: Look? = null
    /** Counts what makes a look that is still on its way worthless: an unlock, or the app or the phone going away. */
    private var turn = 0
    /** When the user last proved who they are to this app: its window runs from then. */
    private var provedAt: Long? = null
    private fun clock() = android.os.SystemClock.elapsedRealtime()

    /**
     * "Open" counts for [OPEN_MOST_MS], and never past the end of the window it was given for. Where the phone's own unlock
     * began that window its end is not known, and it counts for [OPEN_UNSURE_MS] only.
     */
    private fun Look.open(now: Long): Boolean {
        val end = provedAt?.plus(WINDOW_SECONDS * 1000L)
        return !locked && now - at < OPEN_MOST_MS && if (end != null && at < end) now < end else now - at < OPEN_UNSURE_MS
    }

    /** Asks the key store. Never on the main thread; [KeyStoreSilent] when it does not answer. An answer that was overtaken is not kept. */
    private fun look(): Look {
        while (true) {
            val (from, began) = synchronized(this) { turn to clock() }
            val seen = KeyWorker.call { Look(asksForUnlock(), !migrated(), began) }
            synchronized(this) { if (from == turn) { last = seen; return seen } }
        }
    }

    private val looking = java.util.concurrent.atomic.AtomicBoolean()
    /** Looks again for the main thread, which goes on meanwhile. */
    private fun lookAside() {
        if (!looking.compareAndSet(false, true)) return
        KeyWorker.save {
            val seen = try { runCatching { look() }.getOrNull() } finally { looking.set(false) }
            if (seen?.locked == false) android.os.Handler(android.os.Looper.getMainLooper()).post { onOpen?.invoke() }
        }
    }

    /**
     * Runs [post], which shows or hides a text by [locked]. On the main thread with nothing recent known, the key store is asked
     * first, off it, and [post] runs with the answer: a text is hidden because of a lock, not for want of a look. Without an
     * answer it runs too, and hides.
     */
    fun whenKnown(post: () -> Unit) {
        val known = synchronized(this) { last?.let { clock() - it.at < FRESH_MS } == true }
        if (known || lockedOverride != null || !there || !KeyWorker.onMain()) return post()
        KeyWorker.fetch({ locked() }) { post() }
    }

    /** Called on the main thread when it was told "locked" for want of an answer, and the answer is "open". */
    @Volatile internal var onOpen: (() -> Unit)? = null

    /** The app went behind, or the phone's screen went off: what was known of the lock counts no more. */
    fun away() = synchronized(this) { turn++; last = null }

    /**
     * Whether the user must unlock before the saved secrets can be used; null while that is not known. It only says what is
     * known, so it is for the main thread. [checkNeedsUnlock] asks.
     */
    fun needsUnlock(ctx: Context): Boolean? {
        if (!deviceSecure(ctx)) return lockedOverride ?: false
        if (lockedOverride == true || !there) return true
        return synchronized(this) { last?.let { if (it.locked || it.unmigrated) true else if (it.open(clock())) false else null } }
    }

    /** As [needsUnlock], from the key store itself; null when it does not answer. */
    fun checkNeedsUnlock(ctx: Context): Boolean? {
        if (!deviceSecure(ctx) || lockedOverride == true || !there) return needsUnlock(ctx)
        return try { look().let { it.locked || it.unmigrated } } catch (e: KeyStoreSilent) { null }
    }

    /** The last look is some time ago, so it is time for another one. */
    internal val old: Boolean get() = synchronized(this) { last?.let { clock() - it.at >= FRESH_MS } == true }

    /** What [migrate] says when nothing was left to do. */
    internal const val MIGRATED = "already done"
    private const val FRESH_MS = 10_000L
    private const val OPEN_UNSURE_MS = 15_000L
    private const val OPEN_MOST_MS = 300_000L

    /** Test-only override for [locked]; null in production. */
    @Volatile internal var lockedOverride: Boolean? = null
        private set

    internal fun setLockedOverrideForTest(value: Boolean?) { lockedOverride = value }
    /** The new password key was invalidated for good (1.3.2): saved passwords must be typed again. */
    @Volatile var invalidated = false
        private set

    /**
     * True when the new keys can't be used now (the window has passed). False before migration
     * (the old keys need nobody), and for a key invalidated for good, which no unlock can fix
     * ([invalidated] says so instead). Fails closed on anything unexpected. Kept for 10 seconds.
     *
     * 2.3.5: the main thread gets what is known, and "locked" when nothing is ([Look.open]); it never waits. Any other thread
     * asks, and gets "locked" from a key store that does not answer.
     */
    fun locked(): Boolean {
        lockedOverride?.let { return it }
        if (!there) return false
        val now = clock()
        val known = synchronized(this) { last?.let { (!it.open(now)) to (now - it.at < FRESH_MS) } }
        if (known?.second == true) return known.first
        if (KeyWorker.onMain()) { lookAside(); return known?.first ?: true }
        return try { look().locked } catch (e: KeyStoreSilent) { true }
    }

    private fun asksForUnlock(): Boolean {
        if (!has(PW_NEW)) return false
        val r = runCatching {
            aesGcm().init(Cipher.ENCRYPT_MODE, existing(PW_NEW) ?: return@runCatching false)
            false
        }
        val e = r.exceptionOrNull()
        invalidated = e is android.security.keystore.KeyPermanentlyInvalidatedException
        val lastLocked = e != null && !invalidated
        android.util.Log.i("HerdrDroidVault", "lock check: ${if (lastLocked) "locked" else if (invalidated) "key invalidated" else "open"}" + (e?.let { " (${it.javaClass.simpleName})" } ?: ""))
        return lastLocked
    }

    /** After a successful unlock: the window starts again. */
    fun justUnlocked() = synchronized(this) { turn++; provedAt = clock(); last = Look(locked = false, unmigrated = false, at = clock()) }

    internal fun resetForTest() = synchronized(this) { turn++; provedAt = null; last = null; thereForTest = null }

    /**
     * AES-GCM from the Android Keystore's own provider. Asked by name because the SSH library
     * registers BouncyCastle ahead of the platform's providers: with a plain getInstance, a Keystore
     * refusal (not authenticated) fell through to BouncyCastle, which can't use a Keystore key and
     * failed with a NullPointerException instead, hiding that the key was locked (found in the
     * 1.3.1 emulator test).
     */
    private val keystoreProvider: java.security.Provider? by lazy {
        java.security.Security.getProviders().firstOrNull { it.name.startsWith("AndroidKeyStore") && it.getService("Cipher", "AES/GCM/NoPadding") != null }
    }
    internal fun aesGcm(): Cipher = keystoreProvider?.let { Cipher.getInstance("AES/GCM/NoPadding", it) } ?: Cipher.getInstance("AES/GCM/NoPadding")

    /**
     * A cipher ready to use; a key that needs the user outside its window, or one invalidated for
     * good, is [VaultLocked] (1.3.2: invalidation too, so the data it sealed is kept, not deleted).
     */
    internal fun cipher(mode: Int, key: SecretKey, iv: ByteArray? = null): Cipher = try {
        aesGcm().apply { if (iv == null) init(mode, key) else init(mode, key, GCMParameterSpec(128, iv)) }
    } catch (e: android.security.keystore.UserNotAuthenticatedException) {
        synchronized(this) { last = Look(locked = true, unmigrated = last?.unmigrated == true, at = clock()) }
        throw VaultLocked(e)
    } catch (e: android.security.keystore.KeyPermanentlyInvalidatedException) {
        invalidated = true
        throw VaultLocked(e, permanent = true)
    }

    /** True for "this seal can't be opened with its key": AES-GCM authentication failed. */
    fun badSeal(e: Throwable): Boolean {
        var t: Throwable? = e
        while (t != null) { if (t is javax.crypto.AEADBadTagException) return true; t = t.cause.takeIf { it !== t } }
        return false
    }

    /**
     * Re-seals every saved secret and kept chat under the new keys with [Migrator], holding the
     * write lock throughout, and deletes the old keys only when its second pass found nothing left
     * under them. Run right after an authenticated unlock. Returns what happened.
     */
    fun migrate(ctx: Context, store: ServerStore, chatDir: java.io.File): String {
        if (!deviceSecure(ctx)) return "no secure screen lock; the old keys stay"
        val w = lock.writeLock()
        w.lock()
        try {
            // Also on a phone that was done before 2.3.5: the store has to know that the old keys are gone.
            if (migrated()) return MIGRATED.also { store.retireOldKeys(store.all()) }
            KeyWorker.call { newKey(PW_NEW); newKey(CH_NEW) }
            // Each step asks the key store on its own and waits no longer than its limit, so this pass always ends and frees the
            // lock. What it opened comes back here before it is sealed: the key store's thread never waits for the lock held here.
            var seen = emptyList<Server>()
            val r = Migrator(
                servers = { store.all().also { seen = it } },
                saveServer = { to -> store.saveResealed(seen.first { it.id == to.id }, to) },
                isNewSecret = { it.startsWith(PW_PREFIX) },
                resealSecret = { old -> PasswordVault.decrypt(old).let { KeyWorker.call { PasswordVault.sealNew(it) } } },
                dir = chatDir,
                isNewFile = { ChatVault.isNew(it) },
                resealFile = { old -> ChatVault.open(old).let { KeyWorker.call { ChatVault.sealNew(it) } } },
                unreadable = ::badSeal,
            ).run()
            if (!r.complete) return "not finished (${r.stoppedAt}); the old keys stay and it runs again at the next unlock"
            // Everything is under the new keys, checked twice: only now do the old ones go.
            if (!store.retireOldKeys(seen)) return "not finished (a password was saved meanwhile); the old keys stay and it runs again at the next unlock"
            val gone = KeyWorker.call { listOf(PW_OLD, CH_OLD).all { a -> runCatching { ks().deleteEntry(a) }.isSuccess && !has(a) } }
            look()
            return "re-sealed ${r.secrets} secret(s) and ${r.files} chat file(s)" +
                (if (r.setAside > 0) ", set aside ${r.setAside} the old key couldn't open" else "") +
                (if (gone) "; old keys removed" else "; an old key could not be removed yet (nothing is sealed with it now)")
        } catch (e: Exception) {
            return "not finished (${e.javaClass.simpleName}); the old keys stay and it runs again at the next unlock"
        } finally {
            w.unlock()
        }
    }
}

/**
 * A Keystore key that can't be used now: outside its fingerprint window (1.3.1), or [permanent]ly
 * invalidated (1.3.2). Either way the data it sealed is kept, never deleted as damaged.
 */
open class VaultLocked(cause: Throwable, val permanent: Boolean = false, message: String = "HerdrDroid is locked: unlock it to read") : Exception(message, cause)

/** Encrypts saved passwords and key files with an AES key that never leaves the Android Keystore (see [Vaults]). */
object PasswordVault {
    /** New data: the new key once migration is done (or once the new key exists), else the old one. */
    fun encrypt(password: String): String = Vaults.reading {
        val old = if (Vaults.migrated()) null else Vaults.oldKey(Vaults.PW_OLD, Vaults.PW_NEW)
        if (old == null) sealNew(password) else {
            val c = Vaults.cipher(Cipher.ENCRYPT_MODE, old)
            Base64.encodeToString(c.iv + c.doFinal(password.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }
    }

    internal fun sealNew(password: String): String {
        val c = try { Vaults.cipher(Cipher.ENCRYPT_MODE, Vaults.newKey(Vaults.PW_NEW)) } catch (e: VaultLocked) {
            if (!e.permanent) throw e
            Vaults.cipher(Cipher.ENCRYPT_MODE, Vaults.renew(Vaults.PW_NEW))
        }
        return Vaults.PW_PREFIX + Base64.encodeToString(c.iv + c.doFinal(password.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    /** Throws [VaultLocked] outside the window for data under the new key. */
    fun decrypt(blob: String): String = Vaults.reading {
        val isNew = blob.startsWith(Vaults.PW_PREFIX)
        val bytes = Base64.decode(blob.removePrefix(Vaults.PW_PREFIX), Base64.NO_WRAP)
        val key = (if (isNew) Vaults.existing(Vaults.PW_NEW) else Vaults.existing(Vaults.PW_OLD))
            // A v2 blob whose new key is gone was invalidated for good: the caller must say locked, not damaged.
            ?: throw VaultLocked(IllegalStateException("the key for this saved secret is gone"), permanent = isNew)
        val c = Vaults.cipher(Cipher.DECRYPT_MODE, key, bytes.copyOfRange(0, 12))
        String(c.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }
}

/** Seals the chats kept on the phone with an AES key that never leaves the Android Keystore (1.2.9; see [Vaults]). */
object ChatVault {
    private val V3 = byteArrayOf('H'.code.toByte(), 'D'.code.toByte(), 'v'.code.toByte(), '3'.code.toByte())
    private fun header(b: ByteArray, h: ByteArray) = b.size > 4 && b.copyOfRange(0, 4).contentEquals(h)

    /** Sealed under the new key, with or without associated data ("HDv3" or "HDv2"). */
    fun isNew(sealed: ByteArray): Boolean = header(sealed, Vaults.CHAT_MAGIC) || header(sealed, V3)

    /** Sealed with associated data (1.4.1): it opens only for the pane it was written for. */
    fun isBound(sealed: ByteArray): Boolean = header(sealed, V3)

    /**
     * Seals [plain]. With [aad] (1.4.1: the chat store passes the server id, pane id and kind) and the
     * new key, under the "HDv3" header bound to that data. Before the key migration is done, under
     * the old key without it; the migration and then the next load bind it.
     */
    fun seal(plain: ByteArray, aad: ByteArray? = null): ByteArray = Vaults.reading {
        val old = if (Vaults.migrated()) null else Vaults.oldKey(Vaults.CH_OLD, Vaults.CH_NEW)
        if (old == null) sealNew(plain, aad) else {
            val c = Vaults.cipher(Cipher.ENCRYPT_MODE, old)
            c.iv + c.doFinal(plain)
        }
    }

    internal fun sealNew(plain: ByteArray, aad: ByteArray? = null): ByteArray {
        val c = try { Vaults.cipher(Cipher.ENCRYPT_MODE, Vaults.newKey(Vaults.CH_NEW)) } catch (e: VaultLocked) {
            if (!e.permanent) throw e
            Vaults.cipher(Cipher.ENCRYPT_MODE, Vaults.renew(Vaults.CH_NEW))
        }
        if (aad == null) return Vaults.CHAT_MAGIC + c.iv + c.doFinal(plain)
        c.updateAAD(aad)
        return V3 + c.iv + c.doFinal(plain)
    }

    /**
     * Opens a sealed file. Throws [VaultLocked] outside the window for a file under the new key. A
     * bound ("HDv3") file needs the same [aad] it was sealed with: other data fails to authenticate.
     */
    fun open(sealed: ByteArray, aad: ByteArray? = null): ByteArray = Vaults.reading {
        val v3 = header(sealed, V3)
        val isNew = v3 || header(sealed, Vaults.CHAT_MAGIC)
        val body = if (isNew) sealed.copyOfRange(4, sealed.size) else sealed
        val key = (if (isNew) Vaults.existing(Vaults.CH_NEW) else Vaults.existing(Vaults.CH_OLD))
            ?: throw IllegalStateException("the key for this chat file is gone")
        val c = Vaults.cipher(Cipher.DECRYPT_MODE, key, body.copyOfRange(0, 12))
        if (v3) c.updateAAD(aad ?: throw IllegalStateException("this chat file belongs to a pane and needs its ids"))
        c.doFinal(body, 12, body.size - 12)
    }
}

/**
 * SSH keys made on this phone. Each is an ECDSA P-256 key pair inside the Android Keystore, so the
 * private key can sign but can never be read or copied out. (The Keystore has no Ed25519 before
 * Android 13, so ECDSA works on every phone the app supports.)
 */
object SshKeyVault {
    private fun ks() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    // 2.3.5: each asks on [KeyWorker], and throws [KeyStoreSilent] when nothing answers.
    fun exists(alias: String): Boolean = KeyWorker.call { runCatching { ks().containsAlias(alias) }.getOrDefault(false) }

    fun generate(alias: String): Unit = KeyWorker.call {
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        gen.initialize(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
        )
        gen.generateKeyPair()
    }

    fun publicKey(alias: String): PublicKey? = KeyWorker.call { runCatching { ks().getCertificate(alias)?.publicKey }.getOrNull() }

    fun provider(alias: String): KeyProvider? = KeyWorker.call {
        val store = ks()
        val priv = store.getKey(alias, null) as? PrivateKey ?: return@call null
        val pub = store.getCertificate(alias)?.publicKey ?: return@call null
        object : KeyProvider {
            override fun getPrivate(): PrivateKey = priv
            override fun getPublic(): PublicKey = pub
            override fun getType(): KeyType = KeyType.ECDSA256
        }
    }

    fun delete(alias: String) {
        KeyWorker.call { runCatching { ks().deleteEntry(alias) } }
    }
}

/**
 * 2.1.4 (Grok's RC review 4): how a server is named in text that agents receive, such as the
 * cross-server notice. It is the server's name when that is
 * set, otherwise "server N" by its place in [servers] (or "another server" if it is not there).
 * It never contains the account, host or port, which [Server.label] falls back to.
 */
internal fun agentServerLabel(server: Server, servers: List<Server>): String {
    server.name.trim().takeIf { it.isNotEmpty() }?.let { return it }
    val n = servers.indexOfFirst { it.id == server.id }
    return if (n >= 0) "server ${n + 1}" else "another server"
}
