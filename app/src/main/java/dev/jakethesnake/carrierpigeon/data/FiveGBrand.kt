// SPDX-License-Identifier: Apache-2.0
package dev.jakethesnake.carrierpigeon.data

import android.telephony.TelephonyDisplayInfo

/**
 * What the SIM's carrier calls its faster 5G, the one Android reports as
 * [TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED]. Android only says "advanced"; the
 * status bar's "5G UC" or "5G UW" text comes from the carrier's settings on the phone, which apps
 * can't read. So we name it from the SIM's carrier id, and fall back to the generic "5G+".
 *
 * @property label the status-bar name, a brand that is the same in every language.
 */
enum class FiveGBrand(val label: String) {
    /** Android's generic name; AT&T also uses it. */
    PLUS("5G+"),

    /** "5G Ultra Capacity": T-Mobile US and its brands. */
    ULTRA_CAPACITY("5G UC"),

    /** "5G Ultra Wideband": Verizon and its brands. */
    ULTRA_WIDEBAND("5G UW"),
    ;

    companion object {
        /**
         * Android carrier ids (TelephonyManager.getSimCarrierId), from AOSP's carrier_list.textpb.
         * MVNOs have their own ids and may brand it differently, so they get the generic name.
         */
        private val ULTRA_CAPACITY_CARRIERS = setOf(
            1, // T-Mobile - US
            1788, // Sprint, now part of T-Mobile
            1949, // MetroPCS (Metro by T-Mobile)
        )
        private val ULTRA_WIDEBAND_CARRIERS = setOf(
            1839, // Verizon Wireless
            2146, // Visible
        )

        /** @param carrierId the SIM's Android carrier id, or -1 (UNKNOWN_CARRIER_ID). */
        fun forCarrierId(carrierId: Int): FiveGBrand = when (carrierId) {
            in ULTRA_CAPACITY_CARRIERS -> ULTRA_CAPACITY
            in ULTRA_WIDEBAND_CARRIERS -> ULTRA_WIDEBAND
            else -> PLUS
        }
    }
}
