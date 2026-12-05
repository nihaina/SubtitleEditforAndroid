package com.subtitleedit.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerVideoSwipeGestureTest {
    @Test fun sideZonesShareTheirWidthAndAreDeterminedFromTheStartingPosition() {
        val settings = PlayerVideoSwipeSettings(sideWidthPercent = 37)
        assertEquals(PlayerSwipeRegion.LEFT, settings.regionAt(369f, 1000))
        assertEquals(PlayerSwipeRegion.CENTER, settings.regionAt(370f, 1000))
        assertEquals(PlayerSwipeRegion.CENTER, settings.regionAt(629f, 1000))
        assertEquals(PlayerSwipeRegion.RIGHT, settings.regionAt(630f, 1000))

        val halves = settings.copy(sideWidthPercent = 50)
        assertEquals(PlayerSwipeRegion.LEFT, halves.regionAt(499f, 1000))
        assertEquals(PlayerSwipeRegion.RIGHT, halves.regionAt(500f, 1000))
    }

    @Test fun speedAndCustomVolumeStepsAccumulateMovementAndForgetItBetweenGestures() {
        val steps = PlayerSwipeSteps()
        assertEquals(0, steps.take(6f, 16f))
        assertEquals(1, steps.take(15f, 16f))
        assertEquals(0, steps.take(-14f, 16f))
        assertEquals(-2, steps.take(-25f, 16f))
        assertEquals(0, steps.take(14f, 16f))
        steps.reset()
        assertEquals(0, steps.take(5f, 16f))
    }
}
