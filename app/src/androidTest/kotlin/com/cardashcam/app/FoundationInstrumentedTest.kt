package com.cardashcam.app

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented smoke test verifying that MainActivity renders the FoundationScreen successfully.
 */
@RunWith(AndroidJUnit4::class)
class FoundationInstrumentedTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun foundationScreen_launchesAndDisplaysTitle() {
        composeTestRule.onNodeWithText("Car Dash Cam").assertExists()
        composeTestRule.onNodeWithText("P02 Foundation Active").assertExists()
    }
}
