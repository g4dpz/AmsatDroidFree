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
| 500 | whole pipeline | 76 | 64 |
| 2,000 | persist | 76 | 28 |
| 2,000 | parse | 57 | 38 |
| 2,000 | whole pipeline | 123 | 94 |
| 10,000 | persist | 118 | 49 |
| 10,000 | parse | 161 | 166 (noise) |
| 10,000 | validate | 60 | 48 (noise) |
| 10,000 | aggregate | 48 | 55 (noise) |
| 10,000 | whole pipeline | 268 | 269 (noise) |

Saving the aggregate is the clear gain (about half to a third of the time). Parsing, validation and aggregation are
within the run-to-run spread at 10,000 records. The real catalogue is about 100 satellites, below the smallest row, so
none of this is visible to a user; it matters for the storage writes, which happen on every refresh.

## Screens, on the Galaxy A16 emulator (Android 15), idle

`dumpsys gfxinfo` frames rendered in 15 seconds after a reset, two runs each (the emulator draws in software, so only
the frame count means anything; see the performance memory notes).

| Screen | Before | After |
|---|---|---|
| Passes list, one satellite, calculated | 0 / 0 | 0 / 0 |
| Map screen, ISS | 14 / 14 | 15 / 14 |

The redraw rate is the same. Anything the branch saves per frame (the flat footprint, the sliding ground track, the
one-pass-per-tick filter in `rememberActiveByEnd`) is work inside a frame, which a frame count cannot show. It has
not been measured on a device. A tablet (SM-T225) allocation or frame-time profile of one minute on the map screen would
settle it; until then these three are kept for their tests, not for a measured gain.

## Saved data, on a device

The files that 2.5.0 and 2.6.0 write (`provider_cache_*.json`, `keps_aggregate.json`, `keps_*.json`) were generated on
master and stored in `app/src/test/resources/keps_compat_2_5/`; `KepsStorageCompatTest` reads them with the new decoders
and compares the new encoders' output with them as JSON. Android's own `org.json` is not what the JVM tests use (the
library on the test classpath shadows it, even under Robolectric), so on 18 December 2026 the same files were loaded
by the app on the Galaxy A16 emulator, then replaced by a real update (104 satellites) written by the new code and read
back after a restart. Both gave the expected Orbital data diagnostics.
