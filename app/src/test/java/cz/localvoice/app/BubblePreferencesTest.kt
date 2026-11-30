package cz.localvoice.app

import kotlin.test.Test
import kotlin.test.assertEquals

class BubblePreferencesTest {
    @Test
    fun acceptsSupportedSizeAndOpacity() {
        assertEquals(BubblePreferences(115, 40), BubblePreferences.from(115, 40))
    }

    @Test
    fun rejectsUnsupportedPersistedValuesToDefaults() {
        assertEquals(BubblePreferences(), BubblePreferences.from(999, -1))
    }

    @Test
    fun smallButtonRetainsATouchTargetOfAtLeast48Dp() {
        val small = BubblePreferences.from(70, 80)
        assertEquals(40, small.visualDiameterPx(1f))
        assertEquals(48, small.diameterPx(1f))
        assertEquals(49, BubblePreferences().visualDiameterPx(1f))
    }

    @Test
    fun aSavedPositionScalesWithTheSpaceAvailableToTheWholeButton() {
        val position = BubblePosition.fromPixels(20, 375, maxX = 400, maxY = 500)
        assertEquals(40, position.x(800))
        assertEquals(150, position.y(200))
        val edge = BubblePosition.fromPixels(-5, 300, maxX = 100, maxY = 200)
        assertEquals(0, edge.x(200))
        assertEquals(200, edge.y(200))
    }
}
