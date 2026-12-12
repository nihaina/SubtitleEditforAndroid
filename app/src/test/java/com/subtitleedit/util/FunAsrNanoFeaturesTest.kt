package com.subtitleedit.util

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sin

class FunAsrNanoFeaturesTest {
    @Test
    fun stackedFramesMatchKaldiFbankReference() {
        val samples = FloatArray(3200) { (sin(it * 0.037).toFloat() * 0.1f) }
        val features = FunAsrNanoFeatures.extract(samples)
        assertEquals(3, features.size)
        assertEquals(560, features[0].size)
        val expected = floatArrayOf(
            17.295748f, 18.38287f, 18.660849f, 18.44131f, 18.032867f, 16.91902f,
            16.036097f, 15.54889f, 15.121659f, 14.909923f, 14.591428f, 14.555101f,
        )
        expected.forEachIndexed { index, value -> assertEquals(value, features[0][index], 0.005f) }
    }
}
