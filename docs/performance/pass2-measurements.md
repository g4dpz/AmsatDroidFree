# Performance pass 2: what was measured (18 December 2026)

The branch `perf/optimisations-pass2` changes the GP pipeline's storage and parsing, the live ticks, and the map
footprint. These are the before and after figures, so the next pass can weigh the cost of the new code against them.
"Before" is master at `6b29d30`, "after" is the branch with the review fixes.

## GP pipeline, on the development Mac (JVM, `GpAggregationPerformanceTest`)

Median of three runs, milliseconds. The test prints `[GP_PERF]` lines; run it with
`./gradlew :app:cleanTestDebugUnitTest :app:testDebugUnitTest --tests '*GpAggregationPerformanceTest*' -i`.

| Records | Stage | Before | After |
|---|---|---|---|
| 500 | persist | 34 | 19 |
| 500 | parse | 38 | 29 |
| 500 | core (parse+validate+aggregate) | 76 | 64 |
| 2,000 | persist | 76 | 28 |
| 2,000 | parse | 57 | 38 |
| 2,000 | core (parse+validate+aggregate) | 123 | 94 |
| 10,000 | persist | 118 | 49 |
| 10,000 | parse | 161 | 166 (noise) |
| 10,000 | validate | 60 | 48 (noise) |
| 10,000 | aggregate | 48 | 55 (noise) |
| 10,000 | core (parse+validate+aggregate) | 268 | 269 (noise) |

Saving the aggregate is the clear gain. A later rerun of persist alone gave 32 to 18 ms at 500 records, 86 to 57 ms
at 2,000 and 116 to 69 ms at 10,000, so the gain is about 34 to 43 percent; the first table's larger gains came from
a quieter run. The "core" rows cover parsing, validation and aggregation and do not include persistence. The numbers
depend on how the test is invoked (warm or cold JVM, one run or several), so compare only runs made the same way. Parsing, validation and aggregation are
within the run-to-run spread at 10,000 records. The real catalogue is about 100 satellites, below the smallest row, so
none of this is visible to a user; it matters for the storage writes, which happen on every refresh.

## Screens, on the Galaxy A16 emulator (Android 15), idle

`dumpsys gfxinfo` frames rendered in 15 seconds after a reset, two runs each (the emulator draws in software, so only
the frame count means anything; see the performance memory notes).

| Screen | Before | After |
|---|---|---|
| Passes list, one satellite, calculated | 0 / 0 | 0 / 0 |
| Map screen, ISS | 14 / 14 | 15 / 14 |

The redraw rate is the same. A frame count cannot show work done inside a frame, so the tablet was profiled too.

## Screens, on the Galaxy Tab (SM-T225), debug builds

Idle for 45 seconds, three alternating rounds of master (`/tmp/app-base.apk`) against the branch, CPU in ms per second.
Debug builds draw every frame as janky, so only the CPU figure is used.

| Screen | Master | Branch |
|---|---|---|
| Main screen with list | 155.8 | 154.4 (no difference) |
| Map screen | 95.6 (85.6, 95.6, 96.3) | 88.7 (83.2, 88.7, 89.4) |

The map screen uses about 7 percent less CPU on the branch in every round, and the median frame time was 65 ms
against 61 ms. Both ran about 45 frames in 45 seconds. The main screen shows no gain, so the sorted-end-time filter
(`rememberActiveByEnd`) that was tried for the live lists was removed again. The sliding ground track was already on master, so the map gain comes from the flat footprint.

## Saved data, on a device

The files that 2.5.0 and 2.6.0 write (`provider_cache_*.json`, `keps_aggregate.json`, `keps_*.json`) were generated on
master and stored in `app/src/test/resources/keps_compat_2_5/`; `KepsStorageCompatTest` reads them with the new decoders
and compares the new encoders' output with them as JSON. Android's own `org.json` is not what the JVM tests use (the
library on the test classpath shadows it, even under Robolectric), so on 18 December 2026 the same files were loaded
by the app on the Galaxy A16 emulator, then replaced by a real update (104 satellites) written by the new code and read
back after a restart. Both gave the expected Orbital data diagnostics.
