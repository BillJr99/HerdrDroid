package com.billmongan.herdrdroid.herdr

<longcat_arg_value>/**
 * 2.3.6 H1: press the keys under a guard and return the screen as it stood right after, all in one command.
 *
 * The same command [Herdr.cardSendCommand] builds, plus the mark and the dump. Null means the check refused
 * before any key went out, so the caller keeps the full path instead of sending Enter to whatever came next.
 * [DeliveryUncertain] means the keys had started and only the dump failed: the caller must never read the
 * pane as though nothing was typed.
 */
internal suspend fun Herdr.sendKeysAndCapture(
    paneId: String, keys: List<String>, guard: CardGuard, connection: Any,
): String? {
    val command = cardSendCommand(paneId, CardInput.Keys(keys), guard) +
        " && echo $CARD_PASSED_MARK" +
        " && { " + visibleSnapshot(paneId, ansi = true) + "; }"
    val result = runWriteResult(command, connection, WritePermit())
    if (result.exit != 0) {
        // The keys had already gone when the dump failed; the caller must know, or it would read the
        // pane believing nothing was sent.
        if (result.exit < 0 || CARD_PASSED_MARK in result.out.lines().map { it.trim() })
            throw DeliveryUncertain(result.err.ifBlank { result.out }.trim().ifEmpty { "exit ${result.exit}" })
        return null
    }
    return result.out.substringAfter(CARD_PASSED_MARK, "")
}
