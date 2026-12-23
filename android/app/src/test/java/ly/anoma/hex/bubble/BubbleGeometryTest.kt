package ly.anoma.hex.bubble

import ly.anoma.hex.speech.LocalWhisperModel
import ly.anoma.hex.speech.ModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleGeometryTest {

    @Test
    fun hitTestZoneDividesPillIntoThreeEqualThirds() {
        assertEquals(BubbleZone.CANCEL, BubbleGeometry.hitTestZone(0f, 300))
        assertEquals(BubbleZone.CANCEL, BubbleGeometry.hitTestZone(99.9f, 300))
        assertEquals(BubbleZone.WAVEFORM, BubbleGeometry.hitTestZone(100f, 300))
        assertEquals(BubbleZone.WAVEFORM, BubbleGeometry.hitTestZone(200f, 300))
        assertEquals(BubbleZone.CONFIRM, BubbleGeometry.hitTestZone(200.1f, 300))
        assertEquals(BubbleZone.CONFIRM, BubbleGeometry.hitTestZone(300f, 300))
        assertEquals(BubbleZone.WAVEFORM, BubbleGeometry.hitTestZone(50f, 0))
    }

    @Test
    fun snapToNearestEdgeSnapsLeftAndRightWithPadding() {
        assertEquals(20, BubbleGeometry.snapToNearestEdge(currentX = 100, bubbleWidth = 100, screenWidth = 1080, edgePaddingPx = 20))
        assertEquals(960, BubbleGeometry.snapToNearestEdge(currentX = 600, bubbleWidth = 100, screenWidth = 1080, edgePaddingPx = 20))
    }

    @Test
    fun recalculateAnchoredXPreservesEdgeWhenExpandingAndCollapsing() {
        // Right-anchored bubble (width 100 at x=960) expands to pill (width 400) -> x = 1080 - 400 - 20 = 660
        val expandedRight = BubbleGeometry.recalculateAnchoredX(
            currentX = 960, currentWidth = 100, newWidth = 400, screenWidth = 1080, edgePaddingPx = 20
        )
        assertEquals(660, expandedRight)

        // Right-anchored pill (width 400 at x=660) collapses back to bubble (width 100) -> x = 960
        val collapsedRight = BubbleGeometry.recalculateAnchoredX(
            currentX = expandedRight, currentWidth = 400, newWidth = 100, screenWidth = 1080, edgePaddingPx = 20
        )
        assertEquals(960, collapsedRight)

        // Left-anchored bubble stays at edgePaddingPx when expanding
        val expandedLeft = BubbleGeometry.recalculateAnchoredX(
            currentX = 20, currentWidth = 100, newWidth = 400, screenWidth = 1080, edgePaddingPx = 20
        )
        assertEquals(20, expandedLeft)
    }

    @Test
    fun clampYKeepsBubbleWithinScreenBounds() {
        assertEquals(20, BubbleGeometry.clampY(-50, bubbleHeight = 100, screenHeight = 2000, edgePaddingPx = 20))
        assertEquals(1880, BubbleGeometry.clampY(2500, bubbleHeight = 100, screenHeight = 2000, edgePaddingPx = 20))
        assertEquals(500, BubbleGeometry.clampY(500, bubbleHeight = 100, screenHeight = 2000, edgePaddingPx = 20))
    }

    @Test
    fun insertTextAtSelectionHandlesCursorRangeAndFallback() {
        assertEquals("hello brave world", BubbleGeometry.insertTextAtSelection("hello world", 6, 6, "brave "))
        assertEquals("hello galaxy", BubbleGeometry.insertTextAtSelection("hello world", 6, 11, "galaxy"))
        assertEquals("first", BubbleGeometry.insertTextAtSelection("", -1, -1, "first"))
        assertEquals("hello world", BubbleGeometry.insertTextAtSelection("hello", -1, -1, "world"))
        assertEquals("hello world", BubbleGeometry.insertTextAtSelection("hello ", -1, -1, "world"))
    }

    @Test
    fun localWhisperModelMatchingAndLargeTurboStoreMetadata() {
        assertEquals(LocalWhisperModel.Small, LocalWhisperModel.matching(null))
        assertEquals(LocalWhisperModel.Small, LocalWhisperModel.matching("unknown"))
        assertEquals(LocalWhisperModel.Small, LocalWhisperModel.matching("small"))
        assertEquals(LocalWhisperModel.LargeV3Turbo, LocalWhisperModel.matching("large_v3_turbo"))

        assertEquals(574, ModelStore.largeTurbo.megabytes)
        assertTrue(ModelStore.largeTurbo.wifiFirst)
        assertTrue(ModelStore.largeTurbo.fileName.startsWith("whisper-large-v3-turbo-"))
        assertTrue(ModelStore.largeTurbo.fileName.endsWith(".bin"))
    }
}
