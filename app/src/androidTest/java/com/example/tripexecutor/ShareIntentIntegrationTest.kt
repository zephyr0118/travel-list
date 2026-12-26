package com.example.tripexecutor

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShareIntentIntegrationTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun waitForPreview() {
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithText("想去哪些地方", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("想去哪些地方", substring = true).assertIsDisplayed()
    }

    @Test fun AC11_cold_start_text_share_reaches_import_preview() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Day1 上海\n09:00 外滩 60min")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val scenario = ActivityScenario.launch<MainActivity>(intent)
        try { waitForPreview() } finally { scenario.close() }
    }

    @Test fun AC11_hot_share_intent_also_reaches_preview() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity -> activity.onNewIntent(Intent(activity, MainActivity::class.java).apply { action = Intent.ACTION_SEND; type = "text/plain"; putExtra(Intent.EXTRA_TEXT, "第一天 杭州\n下午 西湖") }) }
            waitForPreview()
        } finally { scenario.onActivity { it.finishAndRemoveTask() } }
    }
}

