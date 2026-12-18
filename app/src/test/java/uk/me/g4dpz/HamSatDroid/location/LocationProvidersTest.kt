// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.location

import android.Manifest
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import uk.me.g4dpz.HamSatDroid.testsupport.TestHamSatDroidApp

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestHamSatDroidApp::class)
class LocationProvidersTest {
    private val all = listOf("passive", "gps", "network", "fused")

    @Test
    fun theFusedProviderIsUsedFromAndroid12WhenTheDeviceHasIt() {
        assertEquals(LocationProviders.FUSED, LocationProviders.choose(31, all))
        assertEquals(LocationProviders.FUSED, LocationProviders.choose(34, all))
    }

    @Test
    fun theNetworkProviderIsUsedOnAndroid10And11() {
        assertEquals(LocationManager.NETWORK_PROVIDER, LocationProviders.choose(29, all))
        assertEquals(LocationManager.NETWORK_PROVIDER, LocationProviders.choose(30, all))
    }

    @Test
    fun theNetworkProviderIsTheFallbackWhereThereIsNoFusedProvider() {
        assertEquals(LocationManager.NETWORK_PROVIDER, LocationProviders.choose(34, listOf("passive", "gps", "network")))
    }

    @Test
    fun theGpsProviderIsNeverChosen() {
        assertNull(LocationProviders.choose(34, listOf("passive", "gps")))
        assertNull(LocationProviders.choose(29, listOf("gps")))
    }

    @Test
    fun aDeviceWithNoProviderGetsNull() {
        assertNull(LocationProviders.choose(34, emptyList()))
    }

    @Test
    fun theFetcherAsksForApproximateLocationOnly() {
        val app = ApplicationProvider.getApplicationContext<TestHamSatDroidApp>()
        val fetcher = LocationFetcher(app)
        assertEquals(listOf(Manifest.permission.ACCESS_COARSE_LOCATION), fetcher.missingPermissions())
        // a precise grant left over from an earlier version does not stand in for it
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertEquals(listOf(Manifest.permission.ACCESS_COARSE_LOCATION), fetcher.missingPermissions())
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertEquals(emptyList<String>(), fetcher.missingPermissions())
    }

    @Test
    fun theManifestHoldsApproximateLocationOnly() {
        val app = ApplicationProvider.getApplicationContext<TestHamSatDroidApp>()
        val requested = app.packageManager
            .getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toList()
        assertEquals(true, Manifest.permission.ACCESS_COARSE_LOCATION in requested)
        assertEquals(false, Manifest.permission.ACCESS_FINE_LOCATION in requested)
    }
}
