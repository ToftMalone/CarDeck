package com.cardeck.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class FuelCoarseTest {
    @Test fun positionArrondieADixKilometres() {
        assertEquals("48.9", FuelPrices.coarse(48.858370))
        assertEquals("2.3", FuelPrices.coarse(2.294481))
        assertEquals("-0.6", FuelPrices.coarse(-0.579541))
    }
}
