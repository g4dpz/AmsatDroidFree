// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import android.content.Context
import android.os.Build
import uk.me.g4dpz.HamSatDroid.HamSatDroidApp

/**
 * Builds the app's [AggregatedKepsRepository]: independent caches + atomic aggregate catalogue in `filesDir`,
 * OscarWatch (auto-detected JSON GP / Alpha-5 3LE) + AMSAT.org JSON GP providers, and OscarWatch transponder DB
 * display-name preference.
 */
fun createAggregatedKepsRepository(context: Context): AggregatedKepsRepository {
    val app = context.applicationContext
    val version = try {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "unknown"
    } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
        "unknown"
    }
    val downloader = HttpsKepsDownloader(HttpsKepsDownloader.userAgent(version, Build.VERSION.RELEASE))
    val settings = (app as? HamSatDroidApp)?.settings ?: SettingsRepository(SharedPreferencesStore(app))
    return AggregatedKepsRepository(
        files = FileStore(app.filesDir),
        providers = {
            DefaultProviders.defaults(amsatEndpoint = settings.amsatGpEndpoint.value)
                .map { HttpOrbitalDataProvider(it, downloader) }
        },
        config = { settings.aggregationConfig() },
        preferredNameLookup = { catnum ->
            (app as? HamSatDroidApp)?.transponderDatabase?.value?.nameForNoradId(catnum)
        },
    )
}
