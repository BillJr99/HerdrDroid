package com.billmongan.herdrdroid.board

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.13: a confirmation runs only the offer that was shown, over the connection it was made on. */
class BoardSetupOfferTest {
    private val connection = Any()

    @Test fun theSameOfferOverTheSameConnectionIsStillCurrent() {
        assertTrue(boardSetupStillOffered(BoardSetupKind.NO_PLUGIN, connection, BoardSetupKind.NO_PLUGIN, connection))
        assertTrue(boardSetupStillOffered(BoardSetupKind.EXISTING_STORE, connection, BoardSetupKind.EXISTING_STORE, connection))
    }

    @Test fun createThatBecameUseExistingBoardIsRejected() {
        assertFalse(boardSetupStillOffered(BoardSetupKind.NO_PLUGIN, connection, BoardSetupKind.EXISTING_STORE, connection))
        assertFalse(boardSetupStillOffered(BoardSetupKind.EXISTING_STORE, connection, BoardSetupKind.NO_PLUGIN, connection))
    }

    @Test fun aRetryIsNotACreateEvenThoughBothCreate() {
        assertFalse(boardSetupStillOffered(BoardSetupKind.NO_PLUGIN, connection, BoardSetupKind.RETRY, connection))
    }

    @Test fun aVanishedOfferOrAnotherConnectionIsRejected() {
        assertFalse(boardSetupStillOffered(BoardSetupKind.NO_PLUGIN, connection, null, null))
        assertFalse(boardSetupStillOffered(BoardSetupKind.NO_PLUGIN, connection, BoardSetupKind.NO_PLUGIN, Any()))
        assertFalse(boardSetupStillOffered(BoardSetupKind.NO_PLUGIN, null, BoardSetupKind.NO_PLUGIN, null))
    }

    @Test fun anOfferWithNoActionIsNeverRunnable() {
        assertFalse(boardSetupStillOffered(BoardSetupKind.CORE, connection, BoardSetupKind.CORE, connection))
    }
}
