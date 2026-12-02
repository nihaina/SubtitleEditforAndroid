package com.subtitleedit.feature.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.R
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.util.SubtitleConversionOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SubtitleConversionOptionsLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun deletionFieldsSitSideBySideWhenBothLabelsFit() {
        showDeletionFields(width = 360.dp, fontScale = 1f)
        val first = fieldBounds(R.string.subtitle_conversion_delete_first)
        val last = fieldBounds(R.string.subtitle_conversion_delete_last)

        assertEquals(first.top, last.top)
        assertTrue(first.right < last.left)
    }

    @Test
    fun deletionFieldsStackWhenWidthIsLimited() {
        showDeletionFields(width = 208.dp, fontScale = 1f)
        assertDeletionFieldsStack()
    }

    @Test
    fun largeLabelsFitAboveTheirFieldsOnNarrowScreens() {
        showDeletionFields(width = 208.dp, fontScale = 2f)
        assertDeletionFieldsStack()

        val firstLabel = labelBounds(R.string.subtitle_conversion_delete_first)
        val lastLabel = labelBounds(R.string.subtitle_conversion_delete_last)
        assertTrue(firstLabel.top >= 0.dp)
        assertTrue(firstLabel.bottom <= fieldBounds(R.string.subtitle_conversion_delete_first).top)
        assertTrue(lastLabel.top >= fieldBounds(R.string.subtitle_conversion_delete_first).bottom)
        assertTrue(lastLabel.bottom <= fieldBounds(R.string.subtitle_conversion_delete_last).top)
    }

    private fun assertDeletionFieldsStack() {
        val first = fieldBounds(R.string.subtitle_conversion_delete_first)
        val last = fieldBounds(R.string.subtitle_conversion_delete_last)
        assertEquals(first.left, last.left)
        assertEquals(first.right, last.right)
        assertTrue(first.bottom < last.top)
    }

    private fun showDeletionFields(width: Dp, fontScale: Float) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                SubtitleEditComposeTheme {
                    Box(Modifier.width(width)) {
                        DeleteLineCountFields(SubtitleConversionOptions()) {}
                    }
                }
            }
        }
    }

    private fun fieldBounds(label: Int) = compose.onNode(
        hasSetTextAction() and (hasText(string(label)) or hasContentDescription(string(label)))
    ).getUnclippedBoundsInRoot()

    private fun labelBounds(label: Int) =
        compose.onNodeWithText(string(label), useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun string(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
}
