package com.audframe.app.feature.capture

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BurstGroupAssignerTest {
    @Test
    fun firstPhotoRemainsUngrouped() {
        val decision = assigner().assign("photo-1", "session-1", 1_000, emptyList())

        assertNull(decision.burstGroupId)
        assertNull(decision.previousAnchorIdToUpdate)
    }

    @Test
    fun secondPhotoCreatesGroupAndLaterPhotosReuseIt() {
        val assigner = assigner()
        val first = photo("photo-1", "session-1", 1_000)
        val secondDecision = assigner.assign("photo-2", "session-1", 12_000, listOf(first))
        val second = first.copy(id = "photo-2", offsetMs = 12_000, burstGroupId = secondDecision.burstGroupId)
        val thirdDecision = assigner.assign("photo-3", "session-1", 20_000, listOf(first.copy(burstGroupId = secondDecision.burstGroupId), second))

        assertEquals("burst-1", secondDecision.burstGroupId)
        assertEquals("photo-1", secondDecision.previousAnchorIdToUpdate)
        assertEquals("burst-1", thirdDecision.burstGroupId)
        assertNull(thirdDecision.previousAnchorIdToUpdate)
    }

    @Test
    fun exactlyThirtySecondsJoinsButThirtySecondsAndOneMillisecondStartsAlone() {
        val assigner = assigner()
        val first = photo("photo-1", "session-1", 1_000)
        val atBoundary = assigner.assign("photo-2", "session-1", 31_000, listOf(first))
        val outsideBoundary = assigner.assign("photo-3", "session-1", 31_001, listOf(first))

        assertEquals("burst-1", atBoundary.burstGroupId)
        assertEquals("photo-1", atBoundary.previousAnchorIdToUpdate)
        assertNull(outsideBoundary.burstGroupId)
        assertNull(outsideBoundary.previousAnchorIdToUpdate)
    }

    @Test
    fun outOfOrderPhotoJoinsNearestPhotoWithinBurstWindow() {
        val earlier = photo("photo-1", "session-1", 1_000)
        val later = photo("photo-2", "session-1", 12_000, "burst-1")

        val decision = assigner().assign(
            "photo-3",
            "session-1",
            11_500,
            listOf(earlier.copy(burstGroupId = "burst-1"), later),
        )

        assertEquals("burst-1", decision.burstGroupId)
        assertNull(decision.previousAnchorIdToUpdate)
    }

    @Test
    fun onlyLatestPhotoFromSameSessionCanJoin() {
        val previousSession = photo("photo-other", "session-2", 1_000)
        val sameSessionBookmark = MediaAnchor("bookmark", "session-1", AnchorType.BOOKMARK, 2_000)
        val decision = assigner().assign(
            "photo-1",
            "session-1",
            3_000,
            listOf(previousSession, sameSessionBookmark),
        )

        assertNull(decision.burstGroupId)
        assertNull(decision.previousAnchorIdToUpdate)
    }

    private fun assigner() = BurstGroupAssigner(groupIdFactory = { "burst-1" })

    private fun photo(id: String, sessionId: String, offsetMs: Long, burstGroupId: String? = null) = MediaAnchor(
        id = id,
        sessionId = sessionId,
        type = AnchorType.PHOTO,
        offsetMs = offsetMs,
        burstGroupId = burstGroupId,
    )
}
