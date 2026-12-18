// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.location

import android.location.LocationManager

/**
 * Which location provider the **Use my location** button asks. The app holds approximate location only
 * (`ACCESS_COARSE_LOCATION`), so the GPS provider is never used.
 */
object LocationProviders {
    /** `LocationManager.FUSED_PROVIDER` (API 31), written out so that this code loads on Android 10 and 11 too. */
    const val FUSED = "fused"

    /**
     * The fused provider on Android 12 (API 31) and later when the device has it: it answers from whatever the phone
     * has (GNSS, Wi-Fi, mobile network), so it can work outdoors without a network. Otherwise the network provider,
     * the only one that works with approximate permission on Android 10 and 11, which needs Wi-Fi or a mobile
     * network. Null when the device has neither.
     */
    fun choose(sdkInt: Int, available: Collection<String>): String? = when {
        sdkInt >= 31 && FUSED in available -> FUSED
        LocationManager.NETWORK_PROVIDER in available -> LocationManager.NETWORK_PROVIDER
        else -> null
    }
}
