package com.billmongan.herdrdroid.questions

import android.app.KeyguardManager
import android.os.Build
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import androidx.annotation.RequiresApi
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import com.billmongan.herdrdroid.herdr.sha256Hex
import java.security.KeyStore
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal data class PhonePair(val server: String, val tool: String, val phone: String, val created: Long) {
    init {
        require(server.isNotBlank() && tool.matches(ID) && phone.matches(ID))
    }

    internal fun alias(kind: String) = "approval.${sha256Hex(server.toByteArray())}.$tool.$phone.$kind"

    private companion object {
        val ID = Regex("[0-9a-f]{32}")
    }
}

internal object PhoneKeys {
    private const val ALGORITHM = "HmacSHA256"
    private val request = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    private val digest = Regex("[0-9a-f]{64}")
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun install(pair: PhonePair, routine: ByteArray, overrideKey: ByteArray) {
        try {
            require(routine.size == 32 && overrideKey.size == 32 && !routine.contentEquals(overrideKey))
            check(Build.VERSION.SDK_INT >= 28)
            val keys = store()
            check(!keys.containsAlias(pair.alias("routine")) && !keys.containsAlias(pair.alias("override")))
            try {
                importKey(keys, pair, "routine", routine)
                importKey(keys, pair, "override", overrideKey)
            } catch (failure: Exception) {
                delete(pair)
                throw failure
            }
        } finally {
            routine.fill(0)
            overrideKey.fill(0)
        }
    }

    @RequiresApi(28)
    private fun importKey(keys: KeyStore, pair: PhonePair, kind: String, bytes: ByteArray) {
        val entry = KeyStore.SecretKeyEntry(SecretKeySpec(bytes, ALGORITHM))
        bytes.fill(0)
        val rules = KeyProtection.Builder(KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUnlockedDeviceRequired(true)
        if (kind == "override") {
            rules.setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= 30) {
                rules.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            } else {
                @Suppress("DEPRECATION") rules.setUserAuthenticationValidityDurationSeconds(-1)
            }
        }
        val alias = pair.alias(kind)
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                keys.setEntry(alias, entry, rules.setIsStrongBoxBacked(true).build())
                return
            } catch (failure: Exception) {
                // Some StrongBox implementations cannot import HMAC keys. Keep the same authentication rules.
                if (failure !is java.security.KeyStoreException &&
                    failure !is android.security.keystore.StrongBoxUnavailableException) throw failure
                rules.setIsStrongBoxBacked(false)
            }
        }
        keys.setEntry(alias, entry, rules.build())
    }

    fun delete(pair: PhonePair) {
        val keys = store()
        try {
            keys.deleteEntry(pair.alias("routine"))
        } finally {
            keys.deleteEntry(pair.alias("override"))
        }
    }

    internal fun encode(pair: PhonePair, purpose: String, kind: String, at: Long, decisions: List<List<String>>): ByteArray {
        require(at >= 0 && kind in listOf("routine", "override"))
        if (purpose == "answer") require(decisions.size in 1..50)
        else require(purpose in listOf("confirm", "test") && decisions.isEmpty())
        val seen = mutableSetOf<String>()
        for (row in decisions) {
            require(row.size == 3 && row[0] in listOf("yes", "no") && request.matches(row[1]) &&
                seen.add(row[1]) && digest.matches(row[2]))
        }
        val header = listOf("HerdrDroid", purpose, "1", pair.tool, pair.phone, kind, at.toString(), decisions.size.toString())
        // Each field above is restricted to ASCII, so its length is also its UTF-8 byte count.
        return (header + decisions.flatten()).joinToString("") { "${it.length}:$it" }.toByteArray()
    }

    internal fun sign(mac: Mac, bytes: ByteArray) = mac.doFinal(bytes).joinToString("") { "%02x".format(it) }

    suspend fun proof(
        activity: FragmentActivity,
        label: String,
        pair: PhonePair,
        purpose: String,
        overrideKey: Boolean,
        decisions: List<List<String>>,
        allowed: () -> Boolean
    ): JSONObject? = withContext(Dispatchers.Main.immediate) {
        fun ready() = allowed() && !activity.isFinishing && activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
            activity.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false
        try {
            if (Build.VERSION.SDK_INT < 28 || !ready()) return@withContext null
            val kind = if (overrideKey) "override" else "routine"
            val at = System.currentTimeMillis() / 1000
            val bytes = encode(pair, purpose, kind, at, decisions)
            val mac = withContext(Dispatchers.IO) {
                Mac.getInstance(ALGORITHM).apply { init(store().getKey(pair.alias(kind), null)) }
            }
            if (!ready()) return@withContext null
            if (overrideKey && withTimeoutOrNull(90_000L) { authenticate(activity, label, mac) } != true) return@withContext null
            if (!ready()) return@withContext null
            val signature = withContext(Dispatchers.IO) { sign(mac, bytes) }
            if (!ready()) return@withContext null
            JSONObject().put("v", 1).put("phone", pair.phone).put("key", kind).put("at", at).put("mac", signature)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun authenticate(activity: FragmentActivity, label: String, mac: Mac): Boolean =
        suspendCancellableCoroutine { continuation ->
            val main = ContextCompat.getMainExecutor(activity)
            val prompt = BiometricPrompt(activity, main, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (continuation.isActive) continuation.resume(result.cryptoObject?.mac === mac)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (continuation.isActive) continuation.resume(false)
                }
            })
            val info = BiometricPrompt.PromptInfo.Builder().setTitle("Approval code").setSubtitle(label)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setNegativeButtonText("Cancel").build()
            continuation.invokeOnCancellation { main.execute { prompt.cancelAuthentication() } }
            prompt.authenticate(info, BiometricPrompt.CryptoObject(mac))
        }
}
