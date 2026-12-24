// SPDX-License-Identifier: Apache-2.0
package dev.jakethesnake.carrierpigeon.data

import org.junit.Assert.assertEquals
import org.junit.Test

class FiveGBrandTest {
    @Test
    fun namesTheCarriersOwnLabel() {
        assertEquals(FiveGBrand.ULTRA_CAPACITY, FiveGBrand.forCarrierId(1)) // T-Mobile - US
        assertEquals(FiveGBrand.ULTRA_CAPACITY, FiveGBrand.forCarrierId(1949)) // MetroPCS
        assertEquals(FiveGBrand.ULTRA_WIDEBAND, FiveGBrand.forCarrierId(1839)) // Verizon Wireless
        assertEquals(FiveGBrand.PLUS, FiveGBrand.forCarrierId(1187)) // AT&T
        assertEquals(FiveGBrand.PLUS, FiveGBrand.forCarrierId(-1)) // unknown
    }

    @Test
    fun badgeUsesBrandOnlyForNrAdvanced() {
        assertEquals("5G UC NSA", NetworkKind.NR_NSA_HIGH_BAND.badge(FiveGBrand.ULTRA_CAPACITY))
        assertEquals("5G UW SA", NetworkKind.NR_SA_HIGH_BAND.badge(FiveGBrand.ULTRA_WIDEBAND))
        assertEquals("5G+ NSA", NetworkKind.NR_NSA_HIGH_BAND.badge(FiveGBrand.PLUS))
        assertEquals(NetworkKind.NR_NSA_HIGH_BAND.badge, NetworkKind.NR_NSA_HIGH_BAND.badge(FiveGBrand.PLUS))
        assertEquals("5G NSA", NetworkKind.NR_NSA.badge(FiveGBrand.ULTRA_CAPACITY))
        assertEquals("LTE", NetworkKind.LTE.badge(FiveGBrand.ULTRA_WIDEBAND))
    }
}
