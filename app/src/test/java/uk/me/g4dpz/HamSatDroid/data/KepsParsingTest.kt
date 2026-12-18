// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uk.me.g4dpz.satellite.GroundStationPosition
import uk.me.g4dpz.satellite.SatelliteFactory
import uk.me.g4dpz.satellite.TLE
import java.io.File
import java.util.Date
import kotlin.math.abs

class KepsParsingTest {

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() }

    private val sample get() = OmmJsonParser.parse(resource("celestrak_amateur_sample.json"))

    @Test
    fun parsesTheRecordedCelestrakSample() {
        val parsed = sample
        assertEquals(0, parsed.skipped)
        assertEquals(8, parsed.elements.size)
        val ao7 = parsed.elements.first { it.catnum == 7530 }
        assertEquals("OSCAR 7 (AO-7)", ao7.name)
        assertEquals(2026, ao7.epochYear)
        assertEquals(12.53700304, ao7.meanMotion, 0.0)
        assertEquals(0.0012062, ao7.eccentricity, 0.0)
        assertEquals(4.6821e-5, ao7.bstar, 1e-12)
        assertEquals(-3.9e-7, ao7.meanMotionDot, 1e-15)
        assertEquals(999, ao7.elementSetNo)
        assertEquals(37804, ao7.revAtEpoch)
    }

    @Test
    fun epochBecomesYearAndFractionalDayOfYear() {
        // 2026-11-04 is day 308; 00:29:23.112096 is 1763.112096 s = 0.020406389 of a day.
        val (year, day) = OmmJsonParser.parseEpoch("2026-11-04T00:29:23.112096")
        assertEquals(2026, year)
        assertEquals(308.0 + 1763.112096 / 86400.0, day, 1e-12)
        assertEquals(1.0, OmmJsonParser.parseEpoch("2027-01-01T00:00:00").second, 0.0)
        assertEquals(366.0, OmmJsonParser.parseEpoch("2028-12-31T00:00:00").second, 0.0) // leap year
    }

    @Test
    fun sixDigitCatalogueNumbersAreKept() {
        val parsed = sample
        val big = parsed.elements.filter { it.catnum > 99999 }.map { it.catnum }.sorted()
        assertEquals(listOf(100465, 101095, 101098), big)
        // and they can be turned into satellites that predict positions
        val tle = TLE.fromElements(parsed.elements.first { it.catnum == 101098 })
        assertEquals(101098, tle.catnum)
        val sat = SatelliteFactory.createSatellite(tle)
        val pos = sat.getPosition(GroundStationPosition(52.0, -1.0, 0.0), Date(1793000000000L))
        assertTrue(pos.altitude > 100.0 && pos.altitude < 2000.0)
    }

    @Test
    fun anUnnamedObjectGetsItsInternationalDesignatorAsName() {
        assertEquals("2026-195A", sample.elements.first { it.catnum == 100465 }.name)
    }

    @Test
    fun aDeepSpaceCelestrakRecordIsRecognisedAsDeepSpace() {
        val ao10 = TLE.fromElements(sample.elements.first { it.catnum == 14129 })
        assertTrue(ao10.isDeepspace)
        val ao7 = TLE.fromElements(sample.elements.first { it.catnum == 7530 })
        assertTrue(!ao7.isDeepspace)
    }

    @Test
    fun jsonElementsMatchTheSameSatellitesTle() {
        // The real TLE for AO-7 from Celestrak at the same time as the JSON sample.
        val tleText = """
            OSCAR 7 (AO-7)          
            1 07530U 74089B   26308.02040639 -.00000039  00000+0  46821-4 0  9993
            2 07530 101.9884 322.7152 0012062 223.6405 162.0645 12.53700304378044
        """.trimIndent()
        val fromText = TleTextParser.parse(tleText).elements.single()
        val fromJson = sample.elements.first { it.catnum == 7530 }
        assertEquals(fromText.catnum, fromJson.catnum)
        assertEquals(fromText.epochYear, fromJson.epochYear)
        assertEquals(fromText.epochDay, fromJson.epochDay, 1e-8)
        assertEquals(fromText.meanMotion, fromJson.meanMotion, 1e-9)
        assertEquals(fromText.eccentricity, fromJson.eccentricity, 1e-9)
        assertEquals(fromText.inclination, fromJson.inclination, 1e-9)
        assertEquals(fromText.raan, fromJson.raan, 1e-9)
        assertEquals(fromText.argPerigee, fromJson.argPerigee, 1e-9)
        assertEquals(fromText.meanAnomaly, fromJson.meanAnomaly, 1e-9)
        assertEquals(fromText.bstar, fromJson.bstar, 1e-12)
        assertEquals(fromText.meanMotionDot, fromJson.meanMotionDot, 1e-12)
        assertEquals(fromText.meanMotionDdot, fromJson.meanMotionDdot, 1e-12)
        assertEquals(fromText.elementSetNo, fromJson.elementSetNo)
        assertEquals(fromText.revAtEpoch, fromJson.revAtEpoch)

        // The two routes must also predict the same sky position (epoch differs by under a millisecond).
        val station = GroundStationPosition(52.0, -1.0, 0.0)
        val when1 = Date(1793000000000L)
        val a = SatelliteFactory.createSatellite(TLE.fromElements(fromText)).getPosition(station, when1)
        val b = SatelliteFactory.createSatellite(TLE.fromElements(fromJson)).getPosition(station, when1)
        assertEquals(a.azimuth, b.azimuth, 1e-5)
        assertEquals(a.elevation, b.elevation, 1e-5)
        assertEquals(a.range, b.range, 0.01)
    }

    @Test
    fun badRecordsAreSkippedAndCountedNotFatal() {
        val json = """[
          {"OBJECT_NAME":"GOOD","NORAD_CAT_ID":1,"EPOCH":"2026-11-04T00:00:00","MEAN_MOTION":14.0,"ECCENTRICITY":0.001,
           "INCLINATION":98.0,"RA_OF_ASC_NODE":10.0,"ARG_OF_PERICENTER":20.0,"MEAN_ANOMALY":30.0},
          {"OBJECT_NAME":"NO_MEAN_MOTION","NORAD_CAT_ID":2,"EPOCH":"2026-11-04T00:00:00","ECCENTRICITY":0.001,
           "INCLINATION":98.0,"RA_OF_ASC_NODE":10.0,"ARG_OF_PERICENTER":20.0,"MEAN_ANOMALY":30.0},
          {"OBJECT_NAME":"BAD_EPOCH","NORAD_CAT_ID":3,"EPOCH":"yesterday","MEAN_MOTION":14.0,"ECCENTRICITY":0.001,
           "INCLINATION":98.0,"RA_OF_ASC_NODE":10.0,"ARG_OF_PERICENTER":20.0,"MEAN_ANOMALY":30.0},
          {"OBJECT_NAME":"BAD_ECC","NORAD_CAT_ID":4,"EPOCH":"2026-11-04T00:00:00","MEAN_MOTION":14.0,"ECCENTRICITY":1.5,
           "INCLINATION":98.0,"RA_OF_ASC_NODE":10.0,"ARG_OF_PERICENTER":20.0,"MEAN_ANOMALY":30.0},
          {"OBJECT_NAME":"TEXT_NUMBER","NORAD_CAT_ID":5,"EPOCH":"2026-11-04T00:00:00","MEAN_MOTION":"abc","ECCENTRICITY":0.001,
           "INCLINATION":98.0,"RA_OF_ASC_NODE":10.0,"ARG_OF_PERICENTER":20.0,"MEAN_ANOMALY":30.0},
          "not an object",
          {"OBJECT_NAME":"OLD","NORAD_CAT_ID":6,"EPOCH":"1900-01-01T00:00:00","MEAN_MOTION":14.0,"ECCENTRICITY":0.001,
           "INCLINATION":98.0,"RA_OF_ASC_NODE":10.0,"ARG_OF_PERICENTER":20.0,"MEAN_ANOMALY":30.0}
        ]"""
        val parsed = OmmJsonParser.parse(json)
        assertEquals(listOf("GOOD"), parsed.elements.map { it.name })
        assertEquals(6, parsed.skipped)
    }

    @Test
    fun optionalFieldsDefaultToZero() {
        val json = """[{"OBJECT_NAME":"MIN","NORAD_CAT_ID":9,"EPOCH":"2026-11-04T12:00:00Z","MEAN_MOTION":14.0,
          "ECCENTRICITY":0.001,"INCLINATION":98.0,"RA_OF_ASC_NODE":10.0,"ARG_OF_PERICENTER":20.0,"MEAN_ANOMALY":30.0}]"""
        val e = OmmJsonParser.parse(json).elements.single()
        assertEquals(0.0, e.bstar, 0.0)
        assertEquals(0.0, e.meanMotionDot, 0.0)
        assertEquals(0, e.elementSetNo)
        assertEquals(308.5, e.epochDay, 1e-12)
    }

    @Test
    fun emptyArrayIsValidButEmpty() {
        val parsed = OmmJsonParser.parse("[]")
        assertEquals(0, parsed.elements.size)
        assertEquals(0, parsed.skipped)
    }

    @Test
    fun responsesThatAreNotSatelliteListsAreRejected() {
        val bad = listOf(
            "",
            "No GP data found",
            "Invalid query: \"GROUP=noaa&FORMAT=tle\" (GROUP=noaa not found)",
            "GP data has not updated since your last successful\ndownload of GROUP=active at 2026-03-26 08:10:22 UTC.",
            "<!DOCTYPE html><html><head></head></html>",
            "{\"error\":\"nope\"}",
            "[ {broken json"
        )
        for (text in bad) {
            try {
                OmmJsonParser.parse(text)
                fail("expected InvalidKepsException for: $text")
            } catch (expected: InvalidKepsException) {
                // fine
            }
        }
    }

    // ---- TLE text ----

    @Test
    fun tleParserReadsTheBundledKeps() {
        val parsed = TleTextParser.parse(File("src/main/res/raw/nasabare.txt").readText())
        assertEquals(0, parsed.skipped)
        assertEquals(60, parsed.elements.size)
        assertTrue(parsed.elements.any { it.name == "AO-07" && it.catnum == 7530 })
    }

    @Test
    fun tleParserToleratesBlankLinesAndStrayText() {
        val text = """

            some banner line
            AO-07
            1 07530U 74089B   10027.66381990 -.00000027  00000-0  10000-3 0 06918
            2 07530 101.4121 048.9412 0012004 188.8786 171.2068 12.53577472610845

            trailing junk
        """.trimIndent()
        val parsed = TleTextParser.parse(text)
        assertEquals(listOf("AO-07"), parsed.elements.map { it.name })
    }

    @Test
    fun tleParserSkipsARecordThatCannotBeParsed() {
        val text = """
            GOOD
            1 07530U 74089B   10027.66381990 -.00000027  00000-0  10000-3 0 06918
            2 07530 101.4121 048.9412 0012004 188.8786 171.2068 12.53577472610845
            BROKEN
            1 99999U SHORT
            2 99999 SHORT
        """.trimIndent()
        val parsed = TleTextParser.parse(text)
        assertEquals(listOf("GOOD"), parsed.elements.map { it.name })
        assertEquals(1, parsed.skipped)
    }

    @Test
    fun tleParserDecodesAlpha5SixDigitCatalogueNumbers() {
        val text = """
            BY70-4
            1 A0469U 26195E   26342.08455382  .00005137  00000-0  31610-3 0  9994
            2 A0469  97.5277  54.1093 0010701 272.5894  87.4110 15.10407553 15846
            AO-130
            1 A1095U 26227CH  26342.18455259  .00019211  00000-0  91808-3 0  9993
            2 A1095  97.4407  50.5887 0003328 235.7368 124.3551 15.19055267 10239
            AO-129
            1 A1098U 26227CL  26342.14287589  .00012156  00000-0  59950-3 0  9994
            2 A1098  97.4405  50.4921 0003670 232.9529 127.1370 15.18060126 10224
        """.trimIndent()
        val parsed = TleTextParser.parse(text)
        assertEquals(0, parsed.skipped)
        assertEquals(listOf(100469, 101095, 101098), parsed.elements.map { it.catnum })
        assertEquals(listOf("BY70-4", "AO-130", "AO-129"), parsed.elements.map { it.name })

        // Verify the decoded Alpha-5 TLE propagates cleanly
        val sat = SatelliteFactory.createSatellite(TLE.fromElements(parsed.elements.last()))
        val pos = sat.getPosition(GroundStationPosition(52.0, -1.0, 0.0), Date(1_796_740_000_000L))
        assertTrue(pos.altitude > 100.0 && pos.altitude < 2000.0)
    }

    @Test
    fun parseCatalogueNumberCoversClassicAndAlpha5Boundaries() {
        assertEquals(7530, TLE.parseCatalogueNumber("07530"))
        assertEquals(7530, TLE.parseCatalogueNumber(" 7530"))
        assertEquals(99999, TLE.parseCatalogueNumber("99999"))
        assertEquals(100000, TLE.parseCatalogueNumber("A0000"))
        assertEquals(100469, TLE.parseCatalogueNumber("A0469"))
        assertEquals(179999, TLE.parseCatalogueNumber("H9999"))
        assertEquals(180000, TLE.parseCatalogueNumber("J0000"))
        assertEquals(229999, TLE.parseCatalogueNumber("N9999"))
        assertEquals(230000, TLE.parseCatalogueNumber("P0000"))
        assertEquals(339999, TLE.parseCatalogueNumber("Z9999"))
    }

    @Test
    fun parseCatalogueNumberRejectsInvalidAlpha5Values() {
        for (bad in listOf("", "   ", "I0000", "O0000", "a0469", "A123", "A12345", "A123X", "-1234")) {
            try {
                TLE.parseCatalogueNumber(bad)
                fail("expected IllegalArgumentException for '$bad'")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun tleParserGivesNothingForCelestrakErrorText() {
        assertEquals(0, TleTextParser.parse("Invalid query: \"GROUP=noaa&FORMAT=tle\" (GROUP=noaa not found)").elements.size)
        assertEquals(0, TleTextParser.parse("").elements.size)
    }

    @Test
    fun parsesRecordedAmsatGpFixtureWithNullRecordIsolationAndAmsatNames() {
        val parsed = OmmJsonParser.parse(resource("amsat_gp_sample.json"))
        assertEquals(KepsFormat.OMM_JSON, parsed.detectedFormat)
        assertEquals(7, parsed.elements.size)
        assertEquals(1, parsed.skipped)
        assertEquals(1, parsed.rejected.size)
        assertEquals("HYDRA-W", parsed.rejected.single().name)

        // AMSAT_NAME is preferred over generic OBJECT_NAME ("OBJECT G")
        val umka = parsed.elements.first { it.catnum == 57172 }
        assertEquals("UmKA 1 (RS40S)", umka.name)
        assertEquals("2023-091G", umka.objectId)
        assertEquals(0, umka.ephemerisType)
        assertEquals("U", umka.classificationType)

        // 6-digit NORAD ID from AMSAT GP
        val so131 = parsed.elements.first { it.catnum == 101101 }
        assertEquals("SO-131", so131.name)
    }

    @Test
    fun autoParserDetectsJsonGpAndAlpha5TleAndRejectsGarbage() {
        val jsonParsed = KepsAutoParser.parse("\uFEFF" + resource("amsat_gp_sample.json"))
        assertEquals(KepsFormat.OMM_JSON, jsonParsed.detectedFormat)
        assertEquals(7, jsonParsed.elements.size)

        val tleParsed = KepsAutoParser.parse(resource("oscarwatch_tle_sample.txt"))
        assertEquals(KepsFormat.TLE_TEXT, tleParsed.detectedFormat)
        assertEquals(14, tleParsed.elements.size)
        assertEquals(0, tleParsed.skipped)
        assertEquals("1974-089B", tleParsed.elements.first { it.catnum == 7530 }.objectId)
        assertTrue(tleParsed.elements.any { it.catnum == 101098 && it.name == "AO-129" })

        for (bad in listOf("", "   ", "<html>502 Bad Gateway</html>", "{\"error\":\"rate limit\"}", "No GP data found")) {
            try {
                KepsAutoParser.parse(bad)
                fail("expected InvalidKepsException for '$bad'")
            } catch (expected: InvalidKepsException) {
                // expected
            }
        }
    }

    @Test
    fun ommJsonAcceptsNumericStringsAndNineDigitCatalogueNumbers() {
        val json = """[
          {
            "OBJECT_NAME": "NINE-DIGIT",
            "OBJECT_ID": "2026-999A",
            "NORAD_CAT_ID": "999999999",
            "EPOCH": "2026-12-08T12:00:00.500Z",
            "MEAN_MOTION": "15.12345678",
            "ECCENTRICITY": "0.0012345",
            "INCLINATION": "97.5",
            "RA_OF_ASC_NODE": "120.25",
            "ARG_OF_PERICENTER": "45.5",
            "MEAN_ANOMALY": "314.5",
            "BSTAR": "1.5e-4",
            "MEAN_MOTION_DOT": "2.5e-5",
            "MEAN_MOTION_DDOT": "0",
            "EPHEMERIS_TYPE": "0",
            "CLASSIFICATION_TYPE": "U",
            "ELEMENT_SET_NO": "999",
            "REV_AT_EPOCH": "42",
            "MEAN_ELEMENT_THEORY": "SGP4",
            "UNKNOWN_FUTURE_FIELD": {"nested": true}
          },
          {
            "OBJECT_NAME": "TEN-DIGIT-TOO-BIG",
            "NORAD_CAT_ID": 1000000000,
            "EPOCH": "2026-12-08T12:00:00Z",
            "MEAN_MOTION": 15.0,
            "ECCENTRICITY": 0.001,
            "INCLINATION": 97.5,
            "RA_OF_ASC_NODE": 10.0,
            "ARG_OF_PERICENTER": 20.0,
            "MEAN_ANOMALY": 30.0
          },
          {
            "OBJECT_NAME": "UNSUPPORTED-THEORY",
            "NORAD_CAT_ID": 55555,
            "EPOCH": "2026-12-08T12:00:00Z",
            "MEAN_MOTION": 15.0,
            "ECCENTRICITY": 0.001,
            "INCLINATION": 97.5,
            "RA_OF_ASC_NODE": 10.0,
            "ARG_OF_PERICENTER": 20.0,
            "MEAN_ANOMALY": 30.0,
            "MEAN_ELEMENT_THEORY": "DSST"
          },
          {
            "OBJECT_NAME": "BAD-EPHEMERIS-TYPE",
            "NORAD_CAT_ID": 55556,
            "EPOCH": "2026-12-08T12:00:00Z",
            "MEAN_MOTION": 15.0,
            "ECCENTRICITY": 0.001,
            "INCLINATION": 97.5,
            "RA_OF_ASC_NODE": 10.0,
            "ARG_OF_PERICENTER": 20.0,
            "MEAN_ANOMALY": 30.0,
            "EPHEMERIS_TYPE": 2
          },
          {
            "OBJECT_NAME": "BAD-INCLINATION",
            "NORAD_CAT_ID": 55557,
            "EPOCH": "2026-12-08T12:00:00Z",
            "MEAN_MOTION": 15.0,
            "ECCENTRICITY": 0.001,
            "INCLINATION": 185.0,
            "RA_OF_ASC_NODE": 10.0,
            "ARG_OF_PERICENTER": 20.0,
            "MEAN_ANOMALY": 30.0
          }
        ]"""
        val parsed = OmmJsonParser.parse(json)
        assertEquals(1, parsed.elements.size)
        assertEquals(4, parsed.skipped)
        assertEquals(4, parsed.rejected.size)

        val e = parsed.elements.single()
        assertEquals(999_999_999, e.catnum)
        assertEquals("NINE-DIGIT", e.name)
        assertEquals("2026-999A", e.objectId)
        assertEquals(15.12345678, e.meanMotion, 1e-12)
        assertEquals(1.5e-4, e.bstar, 1e-12)
        assertEquals(42, e.revAtEpoch)
    }

    @Test
    fun fromElementsRejectsInvalidValues() {
        val ok = sample.elements.first()
        for (bad in listOf(
            ok.copy(catnum = 0), ok.copy(epochYear = 1900), ok.copy(epochYear = 2100), ok.copy(epochDay = 0.5),
            ok.copy(epochDay = 400.0), ok.copy(meanMotion = 0.0), ok.copy(meanMotion = Double.NaN),
            ok.copy(eccentricity = 1.0), ok.copy(eccentricity = -0.1), ok.copy(inclination = Double.POSITIVE_INFINITY)
        )) {
            try {
                TLE.fromElements(bad)
                fail("expected IllegalArgumentException for $bad")
            } catch (expected: IllegalArgumentException) {
                // fine
            }
        }
    }

    @Test
    fun differenceInDaysHelperSanity() {
        // guards the assumption used above: 1e-8 day is under a millisecond
        assertTrue(abs(1e-8 * 86400.0) < 0.001)
    }

    @Test
    fun epochMillisTableMatchesJavaTimeAcrossFullYearRange() {
        val base = sample.elements.first()
        for (year in 1957..2056) {
            val expectedStart = java.time.LocalDate.of(year, 1, 1)
                .atStartOfDay()
                .toInstant(java.time.ZoneOffset.UTC)
                .toEpochMilli()
            assertEquals("year $year day 1.0", expectedStart, base.copy(epochYear = year, epochDay = 1.0).epochMillis())
            val expectedHalf = expectedStart + 43_200_000L
            assertEquals("year $year day 1.5", expectedHalf, base.copy(epochYear = year, epochDay = 1.5).epochMillis())
        }
        // Leap vs non-leap day-of-year boundary in validate() and out-of-range epochMillis() fallback
        base.copy(epochYear = 2028, epochDay = 366.999).validate()
        for (outsideYear in listOf(1956, 2057)) {
            val expected = java.time.LocalDate.of(outsideYear, 1, 1)
                .atStartOfDay()
                .toInstant(java.time.ZoneOffset.UTC)
                .toEpochMilli()
            assertEquals(expected, base.copy(epochYear = outsideYear, epochDay = 1.0).epochMillis())
        }
        try {
            base.copy(epochYear = 2026, epochDay = 366.0).validate()
            fail("non-leap year day 366 must be rejected")
        } catch (expected: IllegalArgumentException) {
            // fine
        }
    }

    @Test
    fun parseEpochHandlesFormatsAndRejectsInvalidCalendarDates() {
        // Space separator, UTC suffixes, trimming, leap days (including 400-year rule), and >15-digit fractional seconds
        val base = OmmJsonParser.parseEpoch("2026-11-04T00:29:23.112096")
        assertEquals(base, OmmJsonParser.parseEpoch("  2026-11-04 00:29:23.112096Z  "))
        assertEquals(base, OmmJsonParser.parseEpoch("2026-11-04T00:29:23.112096+00:00"))
        assertEquals(base, OmmJsonParser.parseEpoch("2026-11-04T00:29:23.112096-00:00"))
        assertEquals(2024 to 60.0, OmmJsonParser.parseEpoch("2024-02-29T00:00:00"))
        assertEquals(2000 to 60.0, OmmJsonParser.parseEpoch("2000-02-29T00:00:00"))
        val highPrec = OmmJsonParser.parseEpoch("2026-11-04T00:29:23.1120960000000000001")
        assertEquals(base.first, highPrec.first)
        assertEquals(base.second, highPrec.second, 1e-12)

        for (bad in listOf(
            "2026-02-29T00:00:00",
            "1900-02-29T00:00:00",
            "2100-02-29T00:00:00",
            "2026-04-31T00:00:00",
            "2026-13-01T00:00:00",
            "2026-01-01T24:00:00",
            "2026-01-01T00:60:00",
            "2026-01-01T00:00:60",
            "2026-01-01T00:00:00.",
            "2026-01-01T00:00:00z",
            "2026-01-01\t00:00:00",
            "2026-01-01T00:00:00+01:00",
            "2026-01-01T00:00:00Zextra",
            "2026-01-01",
            "٢٠٢٦-01-01T00:00:00",
        )) {
            try {
                OmmJsonParser.parseEpoch(bad)
                fail("expected IllegalArgumentException for $bad")
            } catch (expected: IllegalArgumentException) {
                // fine
            }
        }
    }

    @Test
    fun anEpochPaddedWithUnicodeSpacesParsesAsItDidBeforeTheRewrite() {
        // String.trim() stripped Unicode white space as well as controls; the allocation-free trim must too
        val plain = OmmJsonParser.parseEpoch("2026-11-04T00:29:23.112096")
        for (pad in listOf(" ", "\t", "\n", "\u00A0", "\u2003", "\u3000")) {
            assertEquals("pad ${pad.toCharArray().map { it.code }}", plain, OmmJsonParser.parseEpoch(pad + "2026-11-04T00:29:23.112096" + pad))
        }
    }
}
