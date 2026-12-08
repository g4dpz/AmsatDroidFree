# AmsatDroidFree — Multi-source JSON GP Orbital Elements Aggregation

**Implementation specification for Antigravity**

**Version:** 1.0  
**Date:** 8 December 2026  
**Project:** https://github.com/g4dpz/AmsatDroidFree

## 1. Objective

Enhance AmsatDroidFree to support the acquisition, validation and aggregation of General Perturbations (GP) orbital elements from multiple independent distribution services.

The aggregation shall be performed entirely on the Android device, without requiring additional server infrastructure.

The implementation shall:

- Support multiple simultaneously enabled orbital data sources.
- Produce a unified satellite catalogue.
- Identify satellites by NORAD catalogue number.
- Support selection by orbital epoch or provider priority.
- Support catalogue numbers beyond the limitations of the traditional TLE format.
- Maintain full backwards compatibility with existing application functionality.
- Continue to operate without an Internet connection using cached orbital elements.

## 2. Preliminary analysis

Before implementing any changes, analyse the existing repository and document:

- Current orbital element acquisition mechanisms.
- Existing TLE parsing implementation.
- SGP4/SDP4 propagator interfaces.
- Satellite identification and catalogue management.
- Persistent storage mechanisms.
- Existing update scheduling.
- User preferences and satellite selection persistence.
- Existing automated tests.
- Dependencies on fixed-width TLE records and five-digit NORAD catalogue numbers.

Produce an implementation plan identifying the affected classes, interfaces, database schemas and UI components.

Reuse existing application architecture and dependencies wherever practical. Do not introduce a new programming language, persistence framework or networking library unnecessarily.

Do not commence substantial architectural changes until the implementation plan has been reviewed.

## 3. Orbital data sources

### 3.1 Initial providers

| Provider | Format | Endpoint |
|---|---|---|
| AMSAT.org | JSON GP | https://newark192.amsat.org/gpdata/current/daily-bulletin.json |
| OscarWatch | JSON GP | https://tle.oscarwatch.org/ |
| Existing providers | TLE/3LE | Retain existing configuration |

The exact endpoints, response structures, content types and HTTP caching capabilities shall be verified before implementation.

The AMSAT endpoint shall be configurable to accommodate its eventual migration from the beta server.

### 3.2 Future providers

The architecture shall permit additional providers without modification of the aggregation engine.

Potential future providers include:

- CelesTrak.
- Custom JSON GP URLs.
- Custom TLE URLs.
- Locally imported orbital elements.

### 3.3 Provider abstraction

Introduce a common orbital data provider interface.

Each provider shall be responsible for:

- Provider identification.
- Endpoint configuration.
- Data retrieval.
- Format detection where appropriate.
- Parsing and normalisation.
- Reporting retrieval errors.
- HTTP cache metadata.
- Last successful retrieval time.

Provider-specific behaviour shall not be embedded in the aggregation engine.

## 4. Common orbital elements model

Introduce or extend an internal orbital elements representation that is independent of the original distribution format.

The model shall support the following GP fields:

| Field | Internal type |
|---|---|
| OBJECT_NAME | String |
| OBJECT_ID | String |
| NORAD_CAT_ID | 64-bit integer |
| EPOCH | UTC timestamp |
| MEAN_MOTION | Double |
| ECCENTRICITY | Double |
| INCLINATION | Double |
| RA_OF_ASC_NODE | Double |
| ARG_OF_PERICENTER | Double |
| MEAN_ANOMALY | Double |
| BSTAR | Double |
| MEAN_MOTION_DOT | Double |
| MEAN_MOTION_DDOT | Double |
| EPHEMERIS_TYPE | Integer |
| CLASSIFICATION_TYPE | String |
| ELEMENT_SET_NO | Integer |
| REV_AT_EPOCH | Integer |

Optional fields shall be handled according to the applicable GP/OMM conventions and propagator requirements.

Additional internal metadata shall include:

- Provider identifier.
- Retrieval timestamp.
- Original data format.
- Validation status.
- Cache status.

Provider metadata shall be maintained separately from the standard orbital elements fields.

## 5. JSON GP parsing

### FR-001 — JSON support

The application shall parse JSON GP orbital element records from each supported provider.

### FR-002 — Numeric representation

The parser shall accommodate valid numeric fields represented as JSON numbers or numeric strings where required by the provider.

### FR-003 — Epoch handling

Epochs shall be interpreted as UTC, including fractional seconds.

Epoch comparisons shall use timestamp values rather than string comparisons.

### FR-004 — Unknown fields

Unrecognised JSON fields shall not cause otherwise valid records to be rejected.

### FR-005 — Record isolation

A malformed individual satellite record shall not cause an otherwise usable bulletin to be rejected.

### FR-006 — Bulletin validation

Malformed JSON, HTML error pages, empty responses and unexpected response structures shall not replace a previously valid provider cache.

## 6. Satellite identification

### FR-007 — Primary identifier

NORAD_CAT_ID shall be the primary key for identifying satellites.

Satellite names shall not be used as unique identifiers.

### FR-008 — Extended catalogue numbers

The application shall support NORAD catalogue numbers of up to nine decimal digits.

Review all relevant:

- Database columns.
- Serialisation mechanisms.
- Preferences.
- UI components.
- Satellite selection mechanisms.
- Propagator interfaces.
- Import and export functions.

Remove assumptions that catalogue numbers contain exactly five digits.

### FR-009 — Satellite aliases

Different names associated with the same NORAD catalogue number shall not create duplicate satellites.

Preserve existing preferred display names and user-defined aliases.

### FR-010 — Legacy identification

Existing TLE records, including Alpha-5 catalogue identifiers where supported, shall be normalised to numeric NORAD catalogue identifiers.

## 7. Orbital element validation

Validate each orbital element set before it becomes eligible for aggregation.

Validation shall include:

- Positive and supported NORAD catalogue number.
- Valid UTC epoch.
- Finite numeric values.
- Positive mean motion.
- Eccentricity greater than or equal to zero and less than one.
- Inclination between zero and 180 degrees.
- Valid angular parameters.
- Presence of all fields required by the propagator.
- Supported ephemeris and mean element theory.
- Successful propagator initialisation.
- Detection of clearly implausible future epochs.

Missing optional metadata shall not cause rejection.

Do not silently substitute zero for missing mandatory orbital parameters.

Validation failures shall be recorded for diagnostics.

A rejected record shall not replace an existing valid orbital element set.

## 8. Aggregation engine

### FR-011 — Catalogue union

The aggregated catalogue shall contain the union of satellites available from all enabled providers with valid cached data.

### FR-012 — Deduplication

The aggregated catalogue shall contain no more than one selected orbital element set per NORAD catalogue number.

### FR-013 — Aggregation strategies

Support two selectable aggregation strategies.

**Strategy A — Newest valid epoch**

Select the valid orbital element set with the most recent epoch, irrespective of provider.

Where epochs are identical, use the configured provider priority.

**Strategy B — Provider priority with fallback**

Select the valid orbital element set from the highest-priority enabled provider containing that satellite.

If the preferred provider does not contain a valid record, or its record exceeds the configured staleness threshold, use the next eligible provider.

### FR-014 — Complete element sets

The selected orbital element set shall originate entirely from one provider record.

Individual orbital parameters shall never be combined from different element sets.

### FR-015 — Deterministic selection

Given identical input data and configuration, aggregation shall always produce identical results, irrespective of download completion order.

### FR-016 — Algorithm efficiency

Use a map keyed by numeric NORAD catalogue number.

The aggregation algorithm should have approximately O(n) time complexity, excluding optional output sorting.

Do not implement nested comparisons between complete provider catalogues.

### FR-017 — Provenance

Retain the selected provider identifier and orbital epoch for every aggregated satellite.

### FR-018 — Epoch regression

An older orbital element set shall not silently replace a newer valid set merely because a provider has temporarily failed or returned older data.

Explicit provider configuration changes, removal of a provider or manual overrides may permit regression. Such changes shall be visible in diagnostics.

## 9. Data acquisition

### FR-019 — Concurrent retrieval

Enabled providers shall be downloaded concurrently using the application's existing asynchronous execution mechanisms.

### FR-020 — Independent failures

Failure of one provider shall not prevent successful updates from another provider.

### FR-021 — HTTP caching

Where supported, use:

- ETag.
- If-None-Match.
- Last-Modified.
- If-Modified-Since.
- HTTP 304 Not Modified responses.

An HTTP 304 response shall retain the existing validated provider cache.

### FR-022 — Network timeouts

Use bounded connection and read timeouts.

Suggested initial values:

- Connection timeout: 10 seconds.
- Read timeout: 30 seconds.

These values shall be configurable internally.

### FR-023 — Retry behaviour

Use bounded retries with exponential backoff.

Do not continuously retry unavailable providers.

### FR-024 — Transport security

Use HTTPS with normal Android certificate validation.

Do not disable certificate validation to accommodate provider errors.

### FR-025 — Resource limits

Enforce reasonable maximum response sizes and record counts to prevent malformed or unexpectedly large responses from exhausting device resources.

## 10. Persistent caching

### FR-026 — Independent provider caches

Maintain a separate last-known-good cache for each provider.

Each cache shall include:

- Validated orbital elements.
- Last successful download timestamp.
- Last validation timestamp.
- HTTP caching metadata.
- Provider endpoint.
- Record count.

### FR-027 — Aggregated catalogue cache

Persist the selected aggregate catalogue so that it is available immediately after application startup.

### FR-028 — Atomic updates

Provider cache updates and aggregate catalogue publication shall be atomic.

The tracking and prediction subsystems shall never observe a partially updated catalogue.

### FR-029 — Offline operation

All existing satellite tracking and prediction functionality shall remain available without an Internet connection, provided valid cached orbital elements exist.

### FR-030 — Total provider failure

If all providers fail:

- Retain the previous aggregate catalogue.
- Retain existing provider caches.
- Report the update failure.
- Continue normal offline operation.

### FR-031 — Catalogue membership

Distinguish between:

- A satellite absent from a successfully downloaded complete bulletin.
- A satellite absent because a provider download failed.
- A satellite whose new record failed validation.
- A satellite removed because its provider was disabled.

A failed download shall not be interpreted as an empty catalogue.

A malformed record shall not be interpreted as deliberate satellite removal.

When a satellite disappears from all successfully refreshed enabled providers, mark it as potentially withdrawn.

Suggested initial removal grace period: seven days.

Preserve associated user preferences even when a satellite is removed from the available orbital catalogue.

## 11. Update scheduling

### FR-032 — Automatic updates

Integrate aggregation with the existing orbital element update mechanism.

If no suitable persistent background scheduler exists, consider Android WorkManager.

### FR-033 — Update intervals

Support:

- Every six hours.
- Every twelve hours.
- Every twenty-four hours.
- Manual updates only.

Suggested default: twenty-four hours.

Preserve existing user update preferences during migration.

### FR-034 — Manual refresh

The existing manual orbital elements refresh operation shall update all enabled providers.

### FR-035 — Concurrent update protection

Prevent overlapping scheduled and manually initiated update operations.

### FR-036 — Configuration changes

Enabling, disabling or reprioritising a provider shall trigger reaggregation of the available caches.

Newly enabled providers without a cache shall be downloaded.

## 12. User interface

### 12.1 Orbital element sources

Extend the existing settings interface to permit multiple enabled providers.

Initial built-in providers (confirmed product scope):

**Orbital element sources**

- [x] OscarWatch
- [x] AMSAT.org JSON GP

Legacy non-amateur CelesTrak groups (`WEATHER`, `CUBESAT`, `RESOURCES`, `NEW`) are intentionally retired from the UI in favour of the two amateur radio providers; additional providers can still be registered later via the `OrbitalDataProvider` abstraction without changing the aggregation engine.

At least one provider shall remain enabled.

### 12.2 Aggregation strategy

Provide the following options:

- Newest valid orbital epoch.
- Preferred provider with fallback.

When provider priority is selected, permit the user to change the provider order.

Suggested initial default: newest valid orbital epoch.

### 12.3 Update interval

Expose the automatic update intervals defined in section 11.

### 12.4 Update status

Display a concise summary following an update.

Example:

> Orbital elements updated.  
> 128 satellites available.  
> AMSAT: 112 records.  
> OscarWatch: 116 records.  
> 100 satellites common to both providers.

If one provider fails, report partial success rather than total failure.

### 12.5 Satellite details

Where appropriate, extend the existing satellite details screen to display:

- NORAD catalogue number.
- Orbital epoch.
- Orbital element age.
- Selected provider.
- Last successful provider update.

### 12.6 Stale orbital elements

Provide a non-intrusive indication when selected orbital elements are stale.

Suggested initial warning threshold: seven days.

Stale elements shall remain available for offline use.

The warning threshold shall not be presented as a guarantee of prediction accuracy.

## 13. Orbital data diagnostics

Introduce a diagnostics screen accessible from Settings.

### 13.1 Provider statistics

Display for each enabled provider:

- Provider name.
- Configured endpoint.
- Last attempted download.
- Last successful download.
- Number of valid records.
- Number of rejected records.
- Number of selected records.
- Current provider status.
- Most recent error.

### 13.2 Catalogue statistics

Display:

- Total unique satellites.
- Satellites common to both initial providers.
- Satellites unique to AMSAT.
- Satellites unique to OscarWatch.
- Selected records by provider.
- Number of stale element sets.

### 13.3 Satellite-level comparison

Allow the user to inspect individual satellites and compare:

- NORAD catalogue number.
- Names supplied by each provider.
- Epoch supplied by each provider.
- Difference between epochs.
- Selected provider.
- Reason for selection.
- Validation status.

Where two records have identical epochs but different orbital parameters, flag the discrepancy.

Do not average conflicting orbital parameters.

### 13.4 Diagnostic export

Consider a shareable plain-text or JSON diagnostic report.

The report shall not include:

- User location.
- Maidenhead locator.
- Callsign.
- Device identifiers.
- Authentication credentials.

No diagnostic information shall be transmitted automatically.

## 14. SGP4/SDP4 integration

### FR-037 — Native GP initialisation

Where supported by the existing propagator, initialise SGP4/SDP4 directly from the common orbital elements model.

### FR-038 — Avoid TLE reconstruction

JSON GP records shall not be converted into traditional fixed-width TLE records as a permanent implementation strategy.

Such conversion may:

- Restrict supported catalogue numbers.
- Reduce numerical precision.
- Introduce rounding errors.
- Restrict epoch representation.

### FR-039 — Unit conversions

Verify all required conversions between GP field units and the internal units expected by the propagator.

Pay particular attention to:

- Degrees and radians.
- Revolutions per day and radians per minute.
- Epoch representation.
- Mean motion derivative conventions.
- BSTAR.
- SGP4 gravity constants and operation mode.

### FR-040 — Existing propagator

Do not replace the existing propagator unnecessarily.

If its interfaces fundamentally depend on TLE strings, identify the minimum changes required to permit direct GP initialisation.

Document any proposed propagator modifications before implementation.

### FR-041 — Numerical compatibility

Existing pass predictions generated from legacy TLE data shall remain consistent with the current production implementation within documented numerical tolerances.

## 15. Existing application integration

The aggregated catalogue shall be available transparently to all existing consumers of orbital data.

This includes, where applicable:

- Satellite selection.
- Pass prediction.
- Live satellite tracking.
- Contact Planner.
- Satellite position displays.
- Azimuth and elevation calculations.
- Range and range-rate calculations.
- Doppler calculations.
- Notifications.
- Existing import and export mechanisms.

All components shall use a consistent catalogue snapshot.

Do not introduce independent orbital element acquisition mechanisms for individual application features.

## 16. Migration and backwards compatibility

Existing installations shall retain:

- Selected satellites.
- Favourites.
- Preferred satellite names.
- Station locations.
- Contact Planner configuration.
- User preferences.
- Existing orbital elements.
- Existing custom source configuration.

Existing TLE records shall be migrated or normalised into the common orbital elements model where necessary.

Existing installations shall not require users to reselect their satellites.

Database migrations shall be non-destructive and covered by automated tests.

Existing installations migrate non-destructively to the two amateur providers (OscarWatch + AMSAT.org JSON GP enabled by default), preserving previously cached orbital data on disk until the first aggregated refresh succeeds. Legacy single-source CelesTrak groups are intentionally retired from the UI.

For new installations, both OscarWatch and AMSAT.org JSON GP are enabled by default.

## 17. Non-functional requirements

### NFR-001 — Performance

Aggregation shall not block the Android UI thread.

Suggested benchmark targets, excluding network retrieval:

| Dataset | Processing target |
|---|---|
| 500 records | Less than 250 ms |
| 2,000 records | Less than 1 second |
| 10,000 records | Less than 3 seconds |

Measure parsing, validation and aggregation separately.

### NFR-002 — Memory

Target less than 20 MB of additional peak working memory when processing 2,000 records.

### NFR-003 — Storage

Use bounded cache storage.

Do not maintain unlimited historical orbital element sets.

### NFR-004 — Battery consumption

Avoid unnecessary network retrieval, frequent wake-ups and continuous background processing.

### NFR-005 — Android compatibility

Maintain compatibility with the application's existing minimum supported Android version.

### NFR-006 — Privacy

The implementation shall not transmit user location, callsign, satellite selections or other personal information to orbital data providers.

No additional analytics or telemetry shall be introduced.

### NFR-007 — Maintainability

Keep the following responsibilities separate:

- Provider retrieval.
- Format parsing.
- Validation.
- Aggregation.
- Persistence.
- Propagator integration.
- User interface.

### NFR-008 — Dependencies

Minimise additional third-party dependencies.

All introduced dependencies shall have licences compatible with the project.

## 18. Automated testing

Use deterministic local fixtures and mocked HTTP responses for automated tests.

Do not make the normal test suite dependent on live upstream services.

### 18.1 Aggregation unit tests

| Test | Expected result |
|---|---|
| Satellite only in AMSAT | Included |
| Satellite only in OscarWatch | Included |
| Satellite in both feeds | One catalogue entry |
| AMSAT has newer epoch | AMSAT selected in newest-epoch mode |
| OscarWatch has newer epoch | OscarWatch selected in newest-epoch mode |
| Identical epochs | Configured priority applied |
| Priority mode with older preferred record | Preferred record selected if eligible |
| Preferred record exceeds staleness threshold | Fallback applied |
| Preferred record invalid | Valid alternative selected |
| Same ID, different names | One satellite |
| Same name, different IDs | Two satellites |
| Duplicate records within a provider | Deterministic selection |
| Six-digit catalogue number | Accepted |
| Nine-digit catalogue number | Accepted |
| Invalid catalogue number | Rejected |
| Invalid epoch | Rejected |
| Invalid eccentricity | Rejected |
| Non-finite numeric value | Rejected |
| Unknown JSON fields | Ignored |
| Missing mandatory field | Rejected |
| Reversed download completion order | Identical result |
| Identical epoch, conflicting parameters | Diagnostic warning |

### 18.2 Network and caching tests

Test:

- Both providers available.
- AMSAT unavailable.
- OscarWatch unavailable.
- Both providers unavailable.
- HTTP 304 response.
- HTTP 404 and 500 responses.
- Network timeout.
- Interrupted download.
- Invalid JSON.
- Empty bulletin.
- HTML response instead of JSON.
- Oversized response.
- Provider returns older orbital elements.
- Device offline at startup.
- Application terminated during cache update.
- Provider disabled and re-enabled.
- Satellite withdrawn from both providers.
- Invalid record in an otherwise valid bulletin.

Verify that no failed update destroys previously valid orbital data.

### 18.3 Propagator regression tests

Use identical orbital elements represented in both legacy TLE and JSON GP formats.

Compare:

- ECI position and velocity.
- Satellite latitude and longitude.
- Satellite altitude.
- Azimuth and elevation.
- Range and range rate.
- AOS.
- LOS.
- TCA.
- Maximum elevation.
- Contact Planner mutual visibility windows.

Use fixed observer locations and UTC timestamps.

Suggested initial numerical tolerances for equivalent input precision:

- Position: 10 metres.
- Velocity: 0.01 metres per second.
- Azimuth and elevation: 0.01 degrees.
- Pass event times: one second.

Account for existing prediction search resolution, coordinate conventions and differences in source precision.

Document and justify any necessary tolerance changes.

Include authoritative SGP4 reference test vectors in addition to comparisons against the existing application.

### 18.4 Android UI tests

Extend the existing automated UI test suite to verify:

- Multiple provider selection.
- Provider priority configuration.
- Aggregation strategy selection.
- Settings persistence.
- Manual refresh.
- Partial update failure.
- Offline startup.
- Diagnostics display.
- Satellite selection persistence.
- Pass prediction.
- Contact Planner.
- Extended catalogue number display.

### 18.5 Migration tests

Test upgrades from representative existing application versions.

Verify that no user settings, favourites or selected satellites are lost.

### 18.6 Performance tests

Measure:

- JSON parsing time.
- Validation time.
- Aggregation time.
- Persistent cache update time.
- Peak memory consumption.
- UI responsiveness during refresh.

Run tests on at least one physical Android device as well as the emulator.

## 19. Suggested implementation phases

### Phase 1 — Repository and provider analysis

- Analyse existing architecture.
- Retrieve both live JSON GP bulletins.
- Compare actual response schemas.
- Identify common and unique satellites.
- Identify differences in numeric representations and epochs.
- Save representative test fixtures.
- Produce implementation plan.

### Phase 2 — Common orbital model

- Introduce or extend the common model.
- Implement JSON GP parsing.
- Retain legacy TLE parsing.
- Implement validation.
- Remove catalogue number restrictions.

### Phase 3 — Aggregation and caching

- Implement provider abstraction.
- Implement aggregation strategies.
- Implement independent caches.
- Implement atomic catalogue publication.
- Complete aggregation unit tests.

### Phase 4 — Propagator integration

- Implement direct GP initialisation.
- Validate unit conversions.
- Complete numerical regression tests.

### Phase 5 — Application integration

- Extend settings.
- Integrate automatic and manual refresh.
- Integrate the aggregated catalogue with existing features.
- Preserve user preferences.

### Phase 6 — Diagnostics

- Implement provider statistics.
- Implement catalogue statistics.
- Implement satellite-level comparisons.
- Implement diagnostic export if approved.

### Phase 7 — Verification

- Execute existing regression tests.
- Execute new unit and integration tests.
- Execute automated Android UI tests.
- Perform physical device testing.
- Measure performance.
- Produce a final implementation report.

## 20. Acceptance criteria

The implementation shall be considered complete when:

1. AMSAT and OscarWatch can be enabled simultaneously.
2. Both feeds can be downloaded and parsed successfully.
3. The aggregate catalogue contains the union of valid satellites from both providers.
4. No duplicate NORAD catalogue identifiers exist.
5. Both aggregation strategies operate deterministically.
6. Extended NORAD catalogue numbers are supported throughout the application.
7. JSON GP elements can initialise the propagator without fixed-width TLE reconstruction.
8. Failure of one provider does not prevent updates from another.
9. Failure of both providers does not destroy cached orbital elements.
10. Offline satellite prediction remains functional.
11. Existing satellite selections and user preferences are preserved.
12. Selected provider and orbital epoch are visible to the user.
13. Existing application functionality passes regression testing.
14. New automated tests pass.
15. No additional server infrastructure is required.

## 21. Deliverables

Antigravity shall produce:

- Repository architecture analysis.
- Live provider schema comparison.
- Implementation plan.
- Updated application source code.
- Automated unit tests.
- Integration tests.
- Android UI tests.
- Representative JSON GP and TLE test fixtures.
- Database migration scripts, if required.
- Performance measurements.
- Updated user documentation.
- Updated developer documentation.
- Summary of architectural decisions.
- Final test and implementation report.

## 22. Out of scope

The following are explicitly outside the initial implementation:

- Centralised aggregation servers.
- User accounts.
- Cloud synchronisation.
- Changes to transponder frequency databases.
- Satellite operational status aggregation.
- Historical orbital element analysis.
- Automatic orbit determination.
- Replacement of the SGP4/SDP4 mathematical model.
- Additional analytics or telemetry.

## 23. References

- AmsatDroidFree: https://github.com/g4dpz/AmsatDroidFree
- AMSAT GP distribution: https://newark192.amsat.org/gpdata/current/
- OscarWatch feed: https://tle.oscarwatch.org/
- OscarWatch documentation: https://oscarwatch.org/docs/satellites
- CelesTrak GP formats: https://celestrak.org/NORAD/documentation/gp-data-formats.php
- CCSDS Orbit Data Messages, applicable OMM specification.
- Android WorkManager: https://developer.android.com/topic/libraries/architecture/workmanager

## 24. Instructions to Antigravity

Treat this document as the requirements baseline.

Begin with Phase 1 only.

Inspect the actual repository and both upstream JSON feeds before making architectural assumptions.

Identify ambiguities, implementation risks and conflicts with existing functionality.

Present the proposed implementation plan for review before modifying production code.

Implement subsequent phases incrementally, maintaining a working application and passing regression tests at each stage.

Do not remove existing functionality or change unrelated application behaviour.

Where requirements cannot be met using the existing architecture, explain the limitation and propose alternatives before proceeding.