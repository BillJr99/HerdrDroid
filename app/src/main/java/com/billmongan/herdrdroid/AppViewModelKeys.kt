package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.diag.LinkDiag
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.KeySource
import com.billmongan.herdrdroid.ssh.authorizedKeysLine
import com.billmongan.herdrdroid.ssh.readKeyFile
import com.billmongan.herdrdroid.store.KEYS_SILENT
import com.billmongan.herdrdroid.store.KeyStoreSilent
import com.billmongan.herdrdroid.store.KeyWorker
import com.billmongan.herdrdroid.store.PasswordVault
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.store.SshKeyVault
import com.billmongan.herdrdroid.store.VaultLocked
import com.billmongan.herdrdroid.store.Vaults
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// 2.3.5: what the view model does with the saved keys and passwords. Nothing here asks for one on the main thread (KeyWorker).

/**
 * One server's sign-in, looked up where the connection is made and not before. What was read is kept for the next reconnect;
 * what could not be read is asked for again then.
 */
class SignIn internal constructor(private val vm: AppViewModel, private val server: Server, private val typed: String?) {
    /** What the last sign-in had to offer. */
    @Volatile var creds = Credentials(null, typed)
        private set
    /** The key store did not answer, so a saved password or key is missing from [creds]. */
    @Volatile var silent: KeyStoreSilent? = null
        private set
    private var whole = false

    private fun <T> saved(read: () -> T): T? = try { read() } catch (e: Exception) {
        if (e is KeyStoreSilent) silent = e else vm.lockedFor(server, e)
        whole = false
        null
    }

    /** Off the main thread. */
    @Synchronized fun look(): Credentials {
        if (whole) return creds
        whole = true
        silent = null
        val key = if (!server.useKey) null else when (server.keyKind) {
            "keystore" -> KeySource.Keystore(server.keystoreAlias)
            "imported" -> server.keyCipher?.let { c ->
                saved { KeySource.Imported(PasswordVault.decrypt(c), server.keyPassCipher?.let { PasswordVault.decrypt(it) }) }
            }
            else -> null
        }
        val password = typed ?: server.passwordCipher?.let { c -> saved { vm.openPassword(c) } }
        creds = Credentials(key, password)
        if (key == null && password == null) silent?.let { throw it }
        return creds
    }

    /** The key made on this phone. When it can't be used now, a password still can. */
    fun key(alias: String) = try { SshKeyVault.provider(alias) } catch (e: KeyStoreSilent) {
        silent = e
        if (creds.password == null) throw e else null
    }
}

/** [server] with [password] encrypted. 2.3.5: a phone that can't do that still signs in and asks again next time; the password is written nowhere. */
internal suspend fun AppViewModel.withPassword(server: Server, password: String): Server = try {
    KeyWorker.off { server.copy(passwordCipher = PasswordVault.encrypt(password)) }
} catch (e: Exception) {
    if (e is kotlinx.coroutines.CancellationException) throw e
    DiagLog.log("connect", "the password was not saved: ${e.javaClass.simpleName}", server.id)
    flash("This phone couldn't save the password, so it will be asked again.")
    server
}

/**
 * A saved secret couldn't be read because the fingerprint window passed (1.3.1): in the
 * background, one notification per server says to unlock, instead of watching failing silently.
 */
internal fun AppViewModel.lockedFor(server: Server, e: Throwable) {
    if (e !is VaultLocked || e is KeyStoreSilent) return
    DiagLog.log("vault", "${LinkDiag.serverTag(server.id)}: saved secret locked (fingerprint window passed)")
    if (!foreground && lockedNoticeSent.add(server.id)) Notify.locked(getApplication(), server.id, server.label)
}

private fun keyComment() = "herdrdroid@" + (android.os.Build.MODEL ?: "android").replace(' ', '-').lowercase()

/** Makes a key for this server inside the phone's Keystore and returns its authorized_keys line. */
internal suspend fun AppViewModel.generateKey(serverId: String): String? {
    val alias = "herdrdroid_ssh_$serverId"
    return try {
        KeyWorker.off {
            SshKeyVault.delete(alias)
            SshKeyVault.generate(alias)
            SshKeyVault.publicKey(alias)?.let { authorizedKeysLine(it, keyComment()) }
        }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
        error = if (e is KeyStoreSilent) KEYS_SILENT else "Couldn't make a key on this phone: ${e.message}"
        null
    }
}

internal fun AppViewModel.forgetGeneratedKey(serverId: String) { KeyWorker.save { SshKeyVault.delete("herdrdroid_ssh_$serverId") } }

/** The authorized_keys line for a server's current key, if it has one. */
internal suspend fun keyLineFor(server: Server): String? = try {
    KeyWorker.off {
        when (server.keyKind) {
            "keystore" -> SshKeyVault.publicKey("herdrdroid_ssh_${server.id}")?.let { authorizedKeysLine(it, keyComment()) }
            "imported" -> server.keyCipher?.let { c ->
                authorizedKeysLine(readKeyFile(PasswordVault.decrypt(c), server.keyPassCipher?.let { PasswordVault.decrypt(it) }), "imported")
            }
            else -> null
        }
    }
} catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }

/** An imported key file, sealed for a server's record, and its authorized_keys line. */
internal class SealedKey(val cipher: String, val passCipher: String?, val line: String)

/** Checks that an imported key file opens (with its passphrase), and seals it. */
internal suspend fun sealKeyFile(pem: String, passphrase: String?): Result<SealedKey> = try {
    Result.success(KeyWorker.off {
        val line = try { authorizedKeysLine(readKeyFile(pem, passphrase), "imported") } catch (e: Exception) {
            throw IllegalArgumentException("That key couldn't be opened. Check the passphrase. (${e.message})")
        }
        SealedKey(PasswordVault.encrypt(pem), passphrase?.let { PasswordVault.encrypt(it) }, line)
    })
} catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }

/**
 * Asks the key store whether the saved secrets need an unlock, and locks the app when they do. No answer never opens a locked
 * app and never proves an open one: it stays open only as long as the last proof is good.
 */
internal fun AppViewModel.askAppLock() {
    val app = getApplication<android.app.Application>()
    // Not known at all: nothing is shown until it is. A start waits for this too.
    val start = locked && !appLock
    lockUnknown = start || foreground && !locked && Vaults.needsUnlock(app) != false
    if (lockAsk?.isActive == true) { lockAskAgain = true; return }
    lockAskAgain = false
    lockAsk = viewModelScope.launch {
        val answer = KeyWorker.off { Vaults.checkNeedsUnlock(app) }
        // Screen-off can invalidate an open answer after the worker returns but before this runs.
        val needs = if (answer == false) Vaults.needsUnlock(app) else answer
        if (lockAskAgain || (answer == false && needs == null)) {
            lockAsk = null
            askAppLock()
            return@launch
        }
        lockUnknown = false
        if (start && locked && needs == false) opened()
        else refreshAppLock(needs ?: (Vaults.needsUnlock(app) != false))
        if (!locked) refreshWaitingSummaryAndTile()
    }
}

/** Says once that the key store is silent, asks it again while the app is in front, and reads what was missed when it answers. */
internal fun AppViewModel.watchKeyStore() {
    var said = false
    viewModelScope.launch {
        // A returning call must interrupt the probe delay so the open chat can reload immediately.
        KeyWorker.silent.collectLatest { silent ->
            if (silent) {
                if (!said) { said = true; flash(KEYS_SILENT) }
                while (KeyWorker.silent.value) {
                    kotlinx.coroutines.delay(KeyWorker.againMs)
                    if (foreground) KeyWorker.save { SshKeyVault.exists("herdrdroid_ask") }
                }
            } else if (said) {
                // The failed startup read may still have its callback queued on the main thread.
                if (keptTyped.reading) keptTyped.retry = true else readTyped()
                refreshAppLock()
                // The open chat's kept questions too, which were not read either.
                (screen as? Screen.Agent)?.let { s -> current?.id?.let { loadedQuestions(it, s.paneId) } }
            }
        }
    }
}
