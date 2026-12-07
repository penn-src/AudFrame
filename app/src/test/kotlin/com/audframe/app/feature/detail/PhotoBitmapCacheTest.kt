package com.audframe.app.feature.detail

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoBitmapCacheTest {
    @Test fun `sample size keeps the decoded long edge strictly within the limit`() {
        // 4000x3000 @ 2048: 4000/2 = 2000 <= 2048 -> sample 2 (was 1 with the old >= guard).
        assertEquals(2, computeSampleSize(4_000, 3_000, 2_048))
        assertEquals(1, computeSampleSize(1_024, 768, 1_024))
        assertEquals(1, computeSampleSize(800, 600, 2_048))
        assertEquals(4, computeSampleSize(8_000, 6_000, 2_048))
        assertEquals(2, computeSampleSize(3_000, 4_000, 2_048))
        assertEquals(8, computeSampleSize(16_000, 12_000, 2_048))
    }

    @Test fun `sample size is one for already small or degenerate inputs`() {
        assertEquals(1, computeSampleSize(0, 0, 1_024))
        assertEquals(1, computeSampleSize(1, 1, 1_024))
        assertEquals(1, computeSampleSize(1_024, 1_024, 0))
    }
}
