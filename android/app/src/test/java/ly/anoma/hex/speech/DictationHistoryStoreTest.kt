package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class DictationHistoryStoreTest {
    private val phoneOld = DictationHistoryItem("ph-1", "Phone local", 1_000L, HistorySource.PhoneLocal)
    private val phoneGpu = DictationHistoryItem("ph-2", "Phone via PC GPU", 3_000L, HistorySource.PhonePcGpu)
    private val pcMid = DictationHistoryItem("pc-1", "Desktop dictation", 2_000L, HistorySource.DesktopPc, "Chrome")

    @Test
    fun mergeAllSortsNewestFirst() {
        val merged = DictationHistoryStore.mergeAndFilter(
            phoneItems = listOf(phoneOld, phoneGpu),
            pcItems = listOf(pcMid),
            filter = HistoryFilter.All,
        )
        assertEquals(listOf("ph-2", "pc-1", "ph-1"), merged.map { it.id })
    }

    @Test
    fun filterPhoneReturnsOnlyPhoneItemsIncludingPcGpu() {
        val phoneOnly = DictationHistoryStore.mergeAndFilter(
            phoneItems = listOf(phoneOld, phoneGpu),
            pcItems = listOf(pcMid),
            filter = HistoryFilter.Phone,
        )
        assertEquals(listOf("ph-2", "ph-1"), phoneOnly.map { it.id })
    }

    @Test
    fun filterPcReturnsOnlyDesktopItems() {
        val pcOnly = DictationHistoryStore.mergeAndFilter(
            phoneItems = listOf(phoneOld, phoneGpu),
            pcItems = listOf(pcMid),
            filter = HistoryFilter.Pc,
        )
        assertEquals(listOf("pc-1"), pcOnly.map { it.id })
    }
}
