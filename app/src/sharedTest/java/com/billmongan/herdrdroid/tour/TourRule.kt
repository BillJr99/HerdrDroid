package com.billmongan.herdrdroid.tour

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher

/**
 * The rule of both tours. On a phone, Compose posts what its effects do next to the main thread. The test rule's own
 * dispatcher goes on at once instead, on whatever thread an effect came back from. The chat was then scrolled from a
 * background thread while the main thread measured it, and its layout stayed broken. This dispatcher keeps such work for the
 * next step of the test clock, which runs on the main thread.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
internal fun tourRule(): ComposeTestRule = createEmptyComposeRule(OnlyOnRequest(StandardTestDispatcher()))

/**
 * Hands the rule its [dispatcher] and then leaves the context. The rule adds its own interceptor to what it was given, and with a
 * plain dispatcher there the context held both. `withContext(Dispatchers.IO)` then took only one of them out, and the app's
 * network calls ran on the main thread, where Android refuses them.
 */
private class OnlyOnRequest(private val dispatcher: CoroutineContext) : CoroutineContext {
    override fun <E : CoroutineContext.Element> get(key: CoroutineContext.Key<E>): E? = dispatcher[key]
    override fun <R> fold(initial: R, operation: (R, CoroutineContext.Element) -> R): R = initial
    override fun plus(context: CoroutineContext): CoroutineContext = context
    override fun minusKey(key: CoroutineContext.Key<*>): CoroutineContext = this
}
