package com.example.tripexecutor

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComposeSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Test fun mainEntryPointsAreReachable() {
        compose.onNodeWithText("沿途").assertIsDisplayed()
        compose.onNodeWithText("行囊").assertIsDisplayed()
        compose.onNodeWithContentDescription("设置").assertIsDisplayed()
        compose.onNodeWithText("收藏").assertIsDisplayed()
        compose.onNodeWithText("行囊").performClick()
        compose.onNodeWithText("计划").assertIsDisplayed()
        compose.onNodeWithText("收藏").performClick()
        compose.onNodeWithText("计划").performClick()
        compose.onNodeWithText("沿途").assertIsDisplayed()
    }
}

