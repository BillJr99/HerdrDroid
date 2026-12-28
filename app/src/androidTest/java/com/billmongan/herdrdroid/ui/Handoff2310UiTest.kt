package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.away.Summary
import com.billmongan.herdrdroid.away.SummaryLine
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.10: the Handoff group of the Summary page, drawn from synthetic lines on an emulator. */
@RunWith(AndroidJUnit4::class)
class Handoff2310UiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun changedCardsAreListedUnderTheHandoffHeadingAndCanBeMarkedRead() {
        compose.setContent {
            SummaryPage(
                Summary(
                    noNews = emptyList(), waiting = emptyList(), stuck = emptyList(), finished = emptyList(),
                    waitingCount = 0,
                    handoff = listOf(
                        SummaryLine("Card b · Blocked · 23:10", urgent = true, opens = "Open board") {},
                        SummaryLine("Alpha: Card a · owner omp · Doing · next: wait for review · 23:10") {},
                    ),
                ),
                onRead = {},
                onBack = {},
            )
        }
        compose.onNodeWithText("Handoff").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Card b · Blocked · 23:10").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Alpha: Card a · owner omp · Doing · next: wait for review · 23:10")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Mark as read").performScrollTo().assertIsDisplayed()
    }

    @Test fun aVisitWithNoChangesStillShowsTheHeading() {
        compose.setContent {
            SummaryPage(Summary(emptyList(), emptyList(), emptyList(), emptyList(), 0), onRead = {}, onBack = {})
        }
        compose.onNodeWithText("Handoff").performScrollTo().assertIsDisplayed()
    }
}
