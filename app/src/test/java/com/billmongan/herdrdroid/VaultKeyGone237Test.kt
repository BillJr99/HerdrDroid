package com.billmongan.herdrdroid

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.store.PasswordVault
import com.billmongan.herdrdroid.store.VaultLocked
import com.billmongan.herdrdroid.store.Vaults
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * bugs-7bc7ee994b: a v2 blob whose new key is invalidated used to throw a bare
 * IllegalStateException, which callers read as damaged data. It is [VaultLocked], permanently for
 * the new key, so the app says locked and keeps what it sealed.
 */
@RunWith(AndroidJUnit4::class)
class VaultKeyGone237Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun blob(new: Boolean): String {
        val bytes = Base64.encodeToString(ByteArray(28), Base64.NO_WRAP)
        return if (new) "v2:$bytes" else bytes
    }

    private fun caught(new: Boolean): VaultLocked? = try {
        Vaults.thereForTest = false
        PasswordVault.decrypt(blob(new))
        null
    } catch (e: VaultLocked) {
        e
    } finally {
        Vaults.resetForTest()
    }

    @Test fun aMissingNewKeyIsPermanentlyLocked() {
        val e = caught(new = true)
        assertTrue("expected VaultLocked, got $e", e != null)
        assertTrue("the new key was invalidated for good", e!!.permanent)
    }

    @Test fun aMissingOldKeyIsLockedButNotPermanent() {
        val e = caught(new = false)
        assertTrue("expected VaultLocked, got $e", e != null)
        assertFalse("an old key can come back", e!!.permanent)
    }
}
