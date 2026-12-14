package dev.nexora.core.browser

import kotlin.test.Test
import kotlin.test.assertEquals

class BrowserSettingsTest {
    @Test
    fun missingValuesGiveTheDefaults() {
        assertEquals(BrowserSettings(), BrowserSettings.restore(null, null, null, null, null))
    }

    @Test
    fun restoresStoredValues() {
        val restored = BrowserSettings.restore("Size", false, false, true, true)
        assertEquals(
            BrowserSettings(SortSpec(SortKey.Size, ascending = false, foldersFirst = false), showHidden = true, gridMode = true),
            restored,
        )
    }

    @Test
    fun unknownSortKeyFallsBackToNameAndKeepsTheRest() {
        val restored = BrowserSettings.restore("Rating", false, true, true, false)
        assertEquals(SortKey.Name, restored.sort.key)
        assertEquals(false, restored.sort.ascending)
        assertEquals(true, restored.showHidden)
    }

    @Test
    fun everySortKeyRoundTripsThroughItsName() {
        SortKey.entries.forEach { key ->
            assertEquals(key, BrowserSettings.restore(key.name, null, null, null, null).sort.key)
        }
    }
}
