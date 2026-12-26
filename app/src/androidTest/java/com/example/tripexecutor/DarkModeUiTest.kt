package com.example.tripexecutor

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.tripexecutor.ui.TripExecutorTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DarkModeUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun AC16_explicit_dark_theme_renders_readable_content() {
        var backgroundLuminance = 1f
        compose.setContent {
            TripExecutorTheme(darkTheme = true) {
                backgroundLuminance = MaterialTheme.colorScheme.background.luminance()
                Text("深色模式可读")
            }
        }
        compose.onNodeWithText("深色模式可读").assertIsDisplayed()
        compose.runOnIdle { assertTrue(backgroundLuminance < .2f) }
    }
}
