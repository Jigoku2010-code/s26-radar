package dev.perflab

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Launches the real activity under Robolectric (API 34), waits for the first diagnostic and visits every tab. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun launchesAndShowsAllTabs() {
        rule.waitUntil(30_000) { rule.onAllNodesWithText("slower than when new", substring = true).fetchSemanticsNodes().isNotEmpty() }
        val expected = linkedMapOf(
            "Plan" to "Ordered by measured impact",
            "Background" to "What actually runs when you are not using it",
            "Kills & crashes" to "Not accessible without Shizuku",
            "Diagnostics" to "Device & firmware",
            "CPU & RAM" to "Processor",
            "Storage" to "Physical capacity",
            "Apps" to "tap for App info",
            "All findings" to "Each item is triggered by a measurement",
            "Benchmark" to "Run benchmark",
            "Reports" to "Change log & rollback",
            "Overview" to "Where the slowdown can come from",
            "Verdict" to "Start here: unlock the full diagnosis",
        )
        expected.forEach { (tab, content) ->
            rule.onNodeWithText(tab).performSemanticsAction(SemanticsActions.OnClick) // tab may be scrolled out of view
            rule.waitForIdle()
            rule.onNodeWithText(content, substring = true).assertExists()
        }
    }
}
