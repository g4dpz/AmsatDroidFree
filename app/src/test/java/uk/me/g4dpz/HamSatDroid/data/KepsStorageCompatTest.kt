// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.me.g4dpz.HamSatDroid.domain.AggregatedCatalogue
import uk.me.g4dpz.HamSatDroid.domain.AggregatedSatellite
import uk.me.g4dpz.HamSatDroid.domain.AggregationStrategy
import uk.me.g4dpz.HamSatDroid.domain.CatalogueStats
import uk.me.g4dpz.HamSatDroid.domain.SelectionReason
import uk.me.g4dpz.satellite.OrbitalElements
import java.math.BigDecimal

/**
 * Upgrade compatibility of the hand-written JSON persistence (perf pass 2). The files in
 * `src/test/resources/keps_compat_2_5/` were written by the code on master before that rewrite, from the data built
 * here. To regenerate them: check out master at `6b29d30` (the encoders before the rewrite), add a throwaway test that
 * builds the same objects as this file and writes them with `ProviderCache`, `AggregatedKepsRepository` and the
 * per-source keps store into a temp directory, run it, and copy the four files over. The throwaway test was not
 * kept: the fixtures are the record, and the test below fails if the encoders drift from them. They include quotes, backslashes, a newline, a control
 * character, accents, a snowflake and a surrogate pair, and every nullable field both set and null.
 *
 * Three things are pinned: the new decoders read those files into exactly the same objects; the new encoders write the
 * same JSON as the old ones (compared as JSON, so key order does not matter); and a damaged container value in a text
 * field reads as absent.
 *
 * These run against the `org.json:json` library on the test classpath, not Android's own `org.json`: the library
 * shadows it even under Robolectric (checked 18 Dec 2026, see the last test), so a Robolectric copy would add nothing.
 * The device implementation was checked by hand on an emulator: the same old files were loaded by the app, and the
 * files the new code wrote were loaded again after a restart.
 */
class KepsStorageCompatTest {

    private fun resource(path: String): String =
        javaClass.classLoader!!.getResourceAsStream(path)!!.bufferedReader().use { it.readText() }

    private fun fixture(name: String) = resource("keps_compat_2_5/$name")

    private val odd = "Ünï \"Q\" \\ / ☃ \uD83D\uDEF0 tab\there"

    private val elements: List<OrbitalElements> by lazy {
        val all = KepsJson.decode(resource("keps_amateur_amsat_20261203.json"))!!.elements
        val picked = listOf(25544, 27607, 43700, 7530, 44909).map { c -> all.first { it.catnum == c } }
        picked + picked[0].copy(name = odd, catnum = 99999, objectId = "2026-001A", ephemerisType = 0, classificationType = "U")
    }

    private val oscarwatch by lazy {
        ProviderCache(
            providerId = ProviderIds.OSCARWATCH, endpoint = "https://tle.oscarwatch.org/", detectedFormat = KepsFormat.OMM_JSON,
            elements = elements, rejectedCount = 3, fetchedAtMillis = 1796305470026L, validatedAtMillis = 1796305471111L,
            lastAttemptMillis = 1796305472222L, etag = "W/\"abc-123\"", lastModified = "Thu, 03 Dec 2026 14:00:00 GMT",
            lastStatus = ProviderStatus.FAILED,
            lastError = "HTTP 503: \"Service\nUnavailable\" \\ ☃ \uD83D\uDEF0 \u0001 end",
            permanentFailureAtMillis = 1796305473333L, permanentFailureEndpoint = "https://old.example.org/x?y=1&z=\"2\"",
        )
    }

    private val amsatEmpty = ProviderCache(
        providerId = ProviderIds.AMSAT_GP, endpoint = "https://newark192.amsat.org/gpdata/current/daily-bulletin.json",
    )

    private val aggregate by lazy {
        val sats = listOf(
            AggregatedSatellite(
                elements[0], ProviderIds.OSCARWATCH, SelectionReason.NEWEST_EPOCH, elements[0].epochMillis(),
                linkedMapOf(ProviderIds.OSCARWATCH to "ISS (ZARYA)", ProviderIds.AMSAT_GP to "ISS"),
                linkedMapOf(ProviderIds.OSCARWATCH to 1796305000000L, ProviderIds.AMSAT_GP to 1796300000000L),
            ),
            AggregatedSatellite(
                elements[1], ProviderIds.AMSAT_GP, SelectionReason.PRIORITY_TIE_BREAK, elements[1].epochMillis(),
                linkedMapOf(ProviderIds.AMSAT_GP to "SO-50"), linkedMapOf(ProviderIds.AMSAT_GP to 1796290000000L), hasParameterDiscrepancy = true,
            ),
            AggregatedSatellite(
                elements[5], ProviderIds.OSCARWATCH, SelectionReason.WITHDRAWAL_GRACE, elements[5].epochMillis(),
                linkedMapOf(ProviderIds.OSCARWATCH to "Ünï \"Q\" ☃"), linkedMapOf(ProviderIds.OSCARWATCH to 1796280000000L),
                withdrawnSinceMillis = 1796295000000L, epochRegressionPrevented = true,
            ),
        )
        AggregatedCatalogue(
            1796305480000L, AggregationStrategy.PROVIDER_PRIORITY, listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP), sats,
            CatalogueStats(3, 1, linkedMapOf(ProviderIds.OSCARWATCH to 1, ProviderIds.AMSAT_GP to 1), linkedMapOf(ProviderIds.OSCARWATCH to 2, ProviderIds.AMSAT_GP to 1), 1, 1, 1),
        )
    }

    @Test
    fun aProviderCacheWrittenByTheOldCodeIsReadBack() {
        assertEquals(oscarwatch, AggregatedKepsStore.decodeProviderCache(fixture(AggregatedKepsStore.providerFileName(ProviderIds.OSCARWATCH))))
        assertEquals(amsatEmpty, AggregatedKepsStore.decodeProviderCache(fixture(AggregatedKepsStore.providerFileName(ProviderIds.AMSAT_GP))))
    }

    @Test
    fun theMetadataReadFromAnOldCacheMatchesTheFullRead() {
        val full = AggregatedKepsStore.decodeProviderCache(fixture(AggregatedKepsStore.providerFileName(ProviderIds.OSCARWATCH)))!!
        val meta = AggregatedKepsStore.decodeProviderCacheMetadata(fixture(AggregatedKepsStore.providerFileName(ProviderIds.OSCARWATCH)))!!
        assertEquals(full.providerId, meta.providerId)
        assertEquals(full.endpoint, meta.endpoint)
        assertEquals(full.detectedFormat, meta.detectedFormat)
        assertEquals(full.rejectedCount, meta.rejectedCount)
        assertEquals(full.fetchedAtMillis, meta.fetchedAtMillis)
        assertEquals(full.validatedAtMillis, meta.validatedAtMillis)
        assertEquals(full.lastAttemptMillis, meta.lastAttemptMillis)
        assertEquals(full.etag, meta.etag)
        assertEquals(full.lastModified, meta.lastModified)
        assertEquals(full.lastStatus, meta.lastStatus)
        assertEquals(full.lastError, meta.lastError)
        assertEquals(full.permanentFailureAtMillis, meta.permanentFailureAtMillis)
        assertEquals(full.permanentFailureEndpoint, meta.permanentFailureEndpoint)
    }

    @Test
    fun anAggregateWrittenByTheOldCodeIsReadBack() {
        assertEquals(aggregate, AggregatedKepsStore.decodeAggregate(fixture("keps_aggregate.json")))
    }

    @Test
    fun aKepsFileWrittenByTheOldCodeIsReadBack() {
        assertEquals(
            StoredKeps("AMATEUR_AMSAT", 1796305470026L, elements),
            KepsJson.decode(fixture("keps_AMATEUR_AMSAT.json")),
        )
        assertEquals(1796305470026L, KepsJson.decodeFetchedAtMillis(fixture("keps_AMATEUR_AMSAT.json")))
    }

    @Test
    fun theNewEncodersWriteTheSameJsonAsTheOldOnes() {
        assertSameJson(fixture(AggregatedKepsStore.providerFileName(ProviderIds.OSCARWATCH)), AggregatedKepsStore.encodeProviderCache(oscarwatch))
        assertSameJson(fixture(AggregatedKepsStore.providerFileName(ProviderIds.AMSAT_GP)), AggregatedKepsStore.encodeProviderCache(amsatEmpty))
        assertSameJson(fixture("keps_aggregate.json"), AggregatedKepsStore.encodeAggregate(aggregate))
        assertSameJson(
            fixture("keps_AMATEUR_AMSAT.json"),
            KepsJson.encode(StoredKeps("AMATEUR_AMSAT", 1796305470026L, elements)),
        )
    }

    @Test
    fun aContainerInATextFieldReadsAsAbsent() {
        val root = JSONObject(fixture(AggregatedKepsStore.providerFileName(ProviderIds.OSCARWATCH)))
        root.put("etag", JSONObject().put("a", 1))
        root.put("lastError", JSONArray().put("x"))
        root.put("lastModified", 12345)
        val damaged = root.toString()
        val cache = AggregatedKepsStore.decodeProviderCache(damaged)!!
        assertNull(cache.etag)
        assertNull(cache.lastError)
        assertNull("a number is not a string either", cache.lastModified)
        assertEquals(oscarwatch.endpoint, cache.endpoint)
        val meta = AggregatedKepsStore.decodeProviderCacheMetadata(damaged)!!
        assertNull(meta.etag)
        assertNull(meta.lastError)
    }

    @Test
    fun aCacheWithoutAnElementsArrayIsRejectedByBothReads() {
        val root = JSONObject(fixture(AggregatedKepsStore.providerFileName(ProviderIds.AMSAT_GP)))
        root.remove("elements")
        assertNull(AggregatedKepsStore.decodeProviderCache(root.toString()))
        assertNull(AggregatedKepsStore.decodeProviderCacheMetadata(root.toString()))
    }

    /**
     * The library turns an object into its text where Android's `optString` returns the fallback. The old decoder
     * relied on Android's answer; the new `optNullableString` checks for a string itself, so both give null.
     */
    @Test
    fun theTestClasspathLibraryDiffersFromAndroidOnAnObjectAsText() {
        assertEquals("{}", JSONObject().put("o", JSONObject()).optString("o", "fb"))
    }

    // ---- JSON comparison: same keys and values, whatever the key order ----

    private fun assertSameJson(expected: String, actual: String) {
        val diff = firstDifference("$", JSONObject(expected), JSONObject(actual))
        assertTrue("JSON differs at $diff", diff == null)
    }

    private fun firstDifference(path: String, a: Any?, b: Any?): String? = when {
        a is JSONObject && b is JSONObject -> {
            val ka = a.keys().asSequence().toSet(); val kb = b.keys().asSequence().toSet()
            if (ka != kb) "$path keys ${ka.symmetricDifference(kb)}"
            else ka.firstNotNullOfOrNull { k -> firstDifference("$path.$k", a.get(k), b.get(k)) }
        }
        a is JSONArray && b is JSONArray ->
            if (a.length() != b.length()) "$path length ${a.length()} vs ${b.length()}"
            else (0 until a.length()).firstNotNullOfOrNull { i -> firstDifference("$path[$i]", a.get(i), b.get(i)) }
        a is Number && b is Number -> if (BigDecimal(a.toString()).compareTo(BigDecimal(b.toString())) == 0) null else "$path $a vs $b"
        a === JSONObject.NULL || b === JSONObject.NULL -> if (a === b) null else "$path $a vs $b"
        else -> if (a == b) null else "$path $a vs $b"
    }

    private fun <T> Set<T>.symmetricDifference(other: Set<T>) = (this - other) + (other - this)
}
