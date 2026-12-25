package com.billmongan.herdrdroid.tour

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher

/**
 * The rule of both tours. On a phone, Compose posts what its effects do next to the main thread. The test rule's own
 * dispatcher goes on at once instead, on whatever thread an effect came back from. The chat was then scrolled from a
 * background thread while the main thread measured it, and its layout stayed broken. This dispatcher keeps such work for the
 * next step of the test clock, which runs on the main thread.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
internal fun tourRule(): ComposeTestRule = createEmptyComposeRule(StandardTestDispatcher())
