package ly.anoma.hex.bubble

internal enum class BubbleZone { CANCEL, WAVEFORM, CONFIRM }

/** Pure geometry and text-insertion helpers for the floating dictation bubble. */
internal object BubbleGeometry {
    fun hitTestZone(x: Float, width: Int): BubbleZone {
        if (width <= 0) return BubbleZone.WAVEFORM
        return when {
            x < width / 3f -> BubbleZone.CANCEL
            x > width * 2f / 3f -> BubbleZone.CONFIRM
            else -> BubbleZone.WAVEFORM
        }
    }

    fun snapToNearestEdge(currentX: Int, bubbleWidth: Int, screenWidth: Int, edgePaddingPx: Int): Int {
        val bubbleCenterX = currentX + bubbleWidth / 2
        val maxLeft = (screenWidth - bubbleWidth - edgePaddingPx).coerceAtLeast(edgePaddingPx)
        return if (bubbleCenterX < screenWidth / 2) edgePaddingPx else maxLeft
    }

    fun recalculateAnchoredX(currentX: Int, currentWidth: Int, newWidth: Int, screenWidth: Int, edgePaddingPx: Int): Int {
        val anchoredRight = (currentX + currentWidth / 2) >= screenWidth / 2
        val maxLeft = (screenWidth - newWidth - edgePaddingPx).coerceAtLeast(edgePaddingPx)
        return if (anchoredRight) maxLeft else edgePaddingPx
    }

    fun clampY(y: Int, bubbleHeight: Int, screenHeight: Int, edgePaddingPx: Int): Int {
        val maxTop = (screenHeight - bubbleHeight - edgePaddingPx).coerceAtLeast(edgePaddingPx)
        return y.coerceIn(edgePaddingPx, maxTop)
    }

    fun insertTextAtSelection(currentText: String, selectionStart: Int, selectionEnd: Int, insertedText: String): String {
        val validSelection = selectionStart in 0..currentText.length && selectionEnd in selectionStart..currentText.length
        return if (validSelection) {
            currentText.substring(0, selectionStart) + insertedText + currentText.substring(selectionEnd)
        } else if (currentText.isEmpty()) {
            insertedText
        } else {
            val separator = if (currentText.last().isWhitespace() || insertedText.firstOrNull()?.isWhitespace() == true) "" else " "
            currentText + separator + insertedText
        }
    }
}
