package com.subtitleedit

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToolsActivityTest {
    @get:Rule val compose = createAndroidComposeRule<ToolsActivity>()

    @Test fun standaloneToolsCanScrollToLastToolAndBack() {
        val first = compose.onNodeWithText(compose.activity.getString(R.string.activity_tools_text_01))
        val last = compose.onNodeWithText(compose.activity.getString(R.string.activity_tools_contentdescription_05))
        val realtime = compose.onNodeWithText(compose.activity.getString(R.string.realtime_subtitle_title))

        first.assertIsDisplayed().assertHasClickAction()
        last.performScrollTo().assertIsDisplayed().assertHasClickAction()
        realtime.performScrollTo().assertIsDisplayed().assertHasClickAction()
        first.performScrollTo().assertIsDisplayed()
    }
}
