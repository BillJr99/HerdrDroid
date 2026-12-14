package com.billmongan.herdrdroid.notify

import com.billmongan.herdrdroid.store.Vaults
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation

/** 2.2.17: the summary's locked-vault redaction, without a real Keystore key. */
@Implements(Vaults::class)
class LockedVaultShadow {
    @Implementation
    fun locked(): Boolean = true
}
