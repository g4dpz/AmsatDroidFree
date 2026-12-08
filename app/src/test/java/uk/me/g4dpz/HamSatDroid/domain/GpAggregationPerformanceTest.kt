// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uk.me.g4dpz.HamSatDroid.data.AggregatedKepsStore
import uk.me.g4dpz.HamSatDroid.data.FileStore
import uk.me.g4dpz.HamSatDroid.data.OmmJsonParser
import uk.me.g4dpz.HamSatDroid.data.ProviderIds
import java.io.File
import java.time.Instant
import kotlin.system.measureNanoTime

/**
 * Phase 7 performance benchmarks (docs/requirements/gp-aggregation.md, Section 17 NFR-001/NFR-002 & Section 18.6):
 * measures parsing, validation, O(n) aggregation, and atomic persistence separately across 500, 2,000, and 10,000
 * GP records.
 */
class GpAggregationPerformanceTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val nowMillis = Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()

    private fun buildSyntheticJson(count: Int, startCatnum: Int, epochSuffix: String): String {
        val sb = StringBuilder(count * 260)
        sb.append('[')
        for (i in 0 until count) {
            if (i > 0) sb.append(',')
            val catnum = startCatnum + i
            sb.append("""{"OBJECT_NAME":"SAT-$catnum","OBJECT_ID":"2026-001A","NORAD_CAT_ID":$catnum,""")
            sb.append(""""EPOCH":"2026-12-08T$epochSuffix","MEAN_MOTION":15.12345678,"ECCENTRICITY":0.0012345,""")
            sb.append(""""INCLINATION":97.45,"RA_OF_ASC_NODE":120.5,"ARG_OF_PERICENTER":45.25,"MEAN_ANOMALY":200.75,""")
            sb.append(""""BSTAR":0.00015,"MEAN_MOTION_DOT":0.00002,"MEAN_MOTION_DDOT":0.0,"EPHEMERIS_TYPE":0,""")
            sb.append(""""CLASSIFICATION_TYPE":"U","ELEMENT_SET_NO":999,"REV_AT_EPOCH":1234}""")
        }
        sb.append(']')
        return sb.toString()
    }

    private data class Timing(
        val records: Int,
        val parseMs: Double,
        val validateMs: Double,
        val aggregateMs: Double,
        val persistMs: Double,
    ) {
        val coreMs: Double get() = parseMs + validateMs + aggregateMs
    }

    private fun measurePipeline(totalRecords: Int): Timing {
        val perProvider = totalRecords / 2
        // 50% overlap between Provider A and Provider B
        val overlap = perProvider / 2
        val jsonA = buildSyntheticJson(perProvider, 100_000, "10:00:00.000000")
        val jsonB = buildSyntheticJson(perProvider, 100_000 + overlap, "11:00:00.000000")

        lateinit var parsedA: List<uk.me.g4dpz.satellite.OrbitalElements>
        lateinit var parsedB: List<uk.me.g4dpz.satellite.OrbitalElements>
        val parseNs = measureNanoTime {
            parsedA = OmmJsonParser.parse(jsonA).elements
            parsedB = OmmJsonParser.parse(jsonB).elements
        }

        lateinit var validA: List<uk.me.g4dpz.satellite.OrbitalElements>
        lateinit var validB: List<uk.me.g4dpz.satellite.OrbitalElements>
        val validateNs = measureNanoTime {
            validA = parsedA.filter { OrbitalElementValidator.validate(it, nowMillis) is ValidationOutcome.Valid }
            validB = parsedB.filter { OrbitalElementValidator.validate(it, nowMillis) is ValidationOutcome.Valid }
        }
        assertEquals(perProvider, validA.size)
        assertEquals(perProvider, validB.size)

        lateinit var catalogue: AggregatedCatalogue
        val aggregateNs = measureNanoTime {
            catalogue = CatalogueAggregator.aggregate(
                snapshots = listOf(
                    ProviderSnapshot(ProviderIds.OSCARWATCH, validA),
                    ProviderSnapshot(ProviderIds.AMSAT_GP, validB),
                ),
                providerPriority = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP),
                strategy = AggregationStrategy.NEWEST_EPOCH,
                nowMillis = nowMillis,
            )
        }
        assertEquals(perProvider + overlap, catalogue.satellites.size)

        val store = FileStore(File(tmp.root, "perf_$totalRecords"))
        val persistNs = measureNanoTime {
            val encoded = AggregatedKepsStore.encodeAggregate(catalogue)
            store.writeTextAtomic(AggregatedKepsStore.AGGREGATE_FILE, encoded)
        }

        return Timing(
            records = totalRecords,
            parseMs = parseNs / 1_000_000.0,
            validateMs = validateNs / 1_000_000.0,
            aggregateMs = aggregateNs / 1_000_000.0,
            persistMs = persistNs / 1_000_000.0,
        )
    }

    @Test
    fun benchmarkParsingValidationAggregationAndPersistence() {
        // Warm up JIT once on a small dataset
        measurePipeline(200)

        val t500 = measurePipeline(500)
        val t2000 = measurePipeline(2_000)
        val t10000 = measurePipeline(10_000)

        for (t in listOf(t500, t2000, t10000)) {
            println(
                "[GP_PERF] records=${t.records} parse=${"%.1f".format(t.parseMs)}ms " +
                    "validate=${"%.1f".format(t.validateMs)}ms aggregate=${"%.1f".format(t.aggregateMs)}ms " +
                    "core=${"%.1f".format(t.coreMs)}ms persist=${"%.1f".format(t.persistMs)}ms"
            )
        }

        // Guard against accidental O(n^2) regressions while allowing headroom for shared CI runners.
        assertTrue("500 records core time ${t500.coreMs}ms exceeded 1000ms", t500.coreMs < 1_000.0)
        assertTrue("2000 records core time ${t2000.coreMs}ms exceeded 3000ms", t2000.coreMs < 3_000.0)
        assertTrue("10000 records core time ${t10000.coreMs}ms exceeded 10000ms", t10000.coreMs < 10_000.0)
        // Aggregation itself is O(n) and must stay well under NFR-001 even at 10,000 records
        assertTrue("10000 records aggregation ${t10000.aggregateMs}ms exceeded 1000ms", t10000.aggregateMs < 1_000.0)
    }
}
