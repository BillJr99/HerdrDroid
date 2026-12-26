package com.billmongan.herdrdroid.herdr

/**
 * 2.3.6 H1: press the keys under a guard and return the screen as it stood right after, all in one command.
 *
 * [CARD_PASSED_MARK] separates the check's line from the dump; null when the check refused, so the caller
 * keeps the full path instead of sending Enter to whatever came next.
 */
internal suspend fun Herdr.sendKeysAndCapture(
    paneId: String, keys: List<String>, guard: CardGuard, connection: Any,
): Pair<String, Boolean>? {
    val command = cardSendCommand(paneId, CardInput.Keys(keys), guard) +
        " && echo $CARD_PASSED_MARK" +
        " && { " + visibleSnapshot(paneId, ansi = true) + "; }"
    val result = runWriteResult(command, connection, WritePermit(), null)
    if (result.exit != 0) return null
    return result.out.substringAfter(CARD_PASSED_MARK, "") to true
}
