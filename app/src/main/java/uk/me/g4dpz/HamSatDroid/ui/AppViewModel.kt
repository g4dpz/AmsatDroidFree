// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import uk.me.g4dpz.HamSatDroid.data.AggregatedKepsRepository
import uk.me.g4dpz.HamSatDroid.data.DownloadOutcome
import uk.me.g4dpz.HamSatDroid.data.KepsRepository
import uk.me.g4dpz.HamSatDroid.data.KepsSource
import uk.me.g4dpz.HamSatDroid.data.KepsStatus
import uk.me.g4dpz.HamSatDroid.data.LoadedKeps
import uk.me.g4dpz.HamSatDroid.data.LocationText
import uk.me.g4dpz.HamSatDroid.data.MultiProviderRefreshResult
import uk.me.g4dpz.HamSatDroid.data.PassStore
import uk.me.g4dpz.HamSatDroid.data.ProviderStatus
import uk.me.g4dpz.HamSatDroid.data.RefreshResult
import uk.me.g4dpz.HamSatDroid.data.SettingsRepository
import uk.me.g4dpz.HamSatDroid.data.StoredPass
import uk.me.g4dpz.HamSatDroid.data.StoredPasses
import uk.me.g4dpz.HamSatDroid.domain.AggregatedCatalogue
import uk.me.g4dpz.HamSatDroid.domain.CalcResult
import uk.me.g4dpz.HamSatDroid.domain.CatnumList
import uk.me.g4dpz.HamSatDroid.domain.ElementAge
import uk.me.g4dpz.HamSatDroid.domain.HomeLocation
import uk.me.g4dpz.HamSatDroid.domain.MapCentre
import uk.me.g4dpz.HamSatDroid.domain.MergedPassCalculator
import uk.me.g4dpz.HamSatDroid.domain.PassCalculator
import uk.me.g4dpz.HamSatDroid.domain.PassHeader
import uk.me.g4dpz.HamSatDroid.domain.PassSummary
import uk.me.g4dpz.HamSatDroid.domain.PassesMode
import uk.me.g4dpz.HamSatDroid.domain.SatelliteChoice
import uk.me.g4dpz.HamSatDroid.domain.SatelliteMotion
import uk.me.g4dpz.HamSatDroid.domain.SatelliteOrder
import uk.me.g4dpz.HamSatDroid.utils.IaruLocator
import uk.me.g4dpz.satellite.GroundStationPosition
import uk.me.g4dpz.satellite.TLE
import java.io.IOException
import java.time.Instant
import java.util.Date

/**
 * Holds the app's state and does its slow work (loading keps, downloading, calculating passes) off the main thread.
 * It replaces the static fields and thread helpers of the old activity, and survives rotation and window resizing.
 *
 * All the heavy dependencies are passed in, so it can be tested without Android.
 *
 * @param workDispatcher where loading, downloading and calculating run
 */
class AppViewModel(
    private val keps: KepsRepository,
    private val passStore: PassStore,
    private val settings: SettingsRepository,
    private val calculator: PassCalculator = PassCalculator(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** Called when the keps or the selected satellite change, so the widget can be redrawn. Default no-op (tests). */
    private val onDataChanged: suspend () -> Unit = {},
    /**
     * Where loading and downloading run. Blocking network and file I/O must not sit on [Dispatchers.Default], whose
     * thread count is the CPU count and which the overview's calculations share: one download waiting on a 30 s
     * read timeout would hold a quarter of a four-core tablet's CPU workers.
     */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mergedCalculator: MergedPassCalculator = MergedPassCalculator(calculator, workDispatcher),
    private val aggregatedKeps: AggregatedKepsRepository? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(
        AppUiState(mode = settings.passesMode.value, hoursAhead = settings.calcHoursAhead.value)
    )
    val state: StateFlow<AppUiState> = _state.asStateFlow()

    /** The satellite selected on the passes screen, or the saved one before the first load; null when there is none. */
    val selectedCatnum: StateFlow<Int?> = _state
        .map { it.selectedCatnum ?: settings.selectedCatnum.value.takeIf { saved -> saved > 0 } }
        .stateIn(
            viewModelScope, SharingStarted.Eagerly,
            _state.value.selectedCatnum ?: settings.selectedCatnum.value.takeIf { it > 0 },
        )

    /** The longitude in the middle of the world map: the home longitude when the setting is on and the home is set, else 0. */
    val mapCentreDeg: StateFlow<Double> = combine(
        settings.centreMapOnHome.state, settings.homeLat.state, settings.homeLon.state,
    ) { on, lat, lon -> MapCentre.longitude(on, lat, lon) }
        .stateIn(
            viewModelScope, SharingStarted.Eagerly,
            MapCentre.longitude(settings.centreMapOnHome.value, settings.homeLat.value, settings.homeLon.value),
        )

    /**
     * The minimum elevation, in degrees, a pass must reach to be listed: 0, 10, 20 or 30. It is the same saved value as
     * the All satellites screen's, so a change on either screen shows on the other.
     */
    val minElevation: StateFlow<Int> = settings.overviewMinElevation.state

    /**
     * Sets the minimum elevation (the shared setting). For the 6, 12 and 24 hour ranges the list only needs filtering
     * again; for "next pass only" the observer set up in `init` calculates again, whichever screen made the change.
     */
    fun setMinElevation(degrees: Int) {
        settings.overviewMinElevation.value = degrees // rejects values other than 0, 10, 20 or 30
    }

    private val _events = Channel<UiEvent>(Channel.BUFFERED)

    /** One-off messages for the user; collect them once and show them. */
    val events: Flow<UiEvent> = _events.receiveAsFlow()

    private val _tles = MutableStateFlow<List<TLE>>(emptyList())

    /** The current elements of every satellite (for the overview); changes when new keps are loaded. */
    val tles: StateFlow<List<TLE>> = _tles.asStateFlow()
    @Volatile
    private var tlesByCatnum: Map<Int, TLE> = emptyMap()
    private var kepsModified: Long? = null
    /** The aggregated catalogue last shown, or null when the single-source copy is; guarded by [reloadLock]. */
    private var appliedCatalogue: AggregatedCatalogue? = null
    private var calcJob: Job? = null

    /**
     * Counts calculations started, and is bumped when results are invalidated (a change of mode or of the chosen list);
     * a calculation publishes and saves only while its generation is still current. The check, the publishing and
     * the saving happen under [resultLock], as does invalidation, so a result finishing on the worker thread just as
     * the user switches mode cannot reappear, or recreate `passes.json`, after it was cleared.
     */
    @Volatile
    private var calcGeneration = 0
    private val resultLock = Any()
    private var rawPasses: List<StoredPass> = emptyList()

    // Declared before init: the first load starts there.
    private val reloadLock = Any()

    init {
        viewModelScope.launch(ioDispatcher) { initialLoad() }
        // A change of source, from the menu or from the Settings screen, shows that source's stored copy at once and
        // without a download (each source keeps its own copy). A download that follows reloads again when it arrives.
        viewModelScope.launch(ioDispatcher) {
            settings.kepsSource.state.drop(1).collect { reload(currentSelection()) }
        }
        // Multi-source config changes (enabling/disabling providers, priority order, aggregation strategy) re-aggregate
        // immediately from cached provider data (FR-036). Only newly enabled providers without a cache trigger a
        // background fetch, and only when automatic updates are enabled.
        if (aggregatedKeps != null) {
            viewModelScope.launch(ioDispatcher) {
                var previousEnabled = settings.enabledProviders.value
                combine(
                    settings.enabledProviders.state,
                    settings.providerPriority.state,
                    settings.aggregationStrategy.state,
                ) { enabled, priority, strategy -> Triple(enabled, priority, strategy) }
                    .drop(1)
                    .collect { (enabled, _, _) ->
                        val newlyEnabled = enabled.filter { it !in previousEnabled }
                        previousEnabled = enabled
                        val r = aggregatedKeps.reaggregateWithVersion(allowEpochRegression = true)
                        if (r.catalogue != null) {
                            applyLoadedCatalogue(r.catalogue, r.version, r.modifiedMillis, currentSelection())
                        } else {
                            reload(currentSelection())
                        }
                        if (newlyEnabled.isNotEmpty() && settings.kepsUpdateInterval.value.isAutomatic) {
                            val missingCache = newlyEnabled.any { id ->
                                val cache = aggregatedKeps.loadProviderCache(id)
                                cache == null || cache.elements.isEmpty()
                            }
                            if (missingCache) {
                                refreshAggregatedNow(userRequested = false)
                            }
                        }
                    }
            }
        }
        // The minimum elevation is shared with the All satellites screen, so it can change from either. For "next pass
        // only" the result depends on it, so a result on screen, or one being calculated, is calculated again, keeping
        // the selected pass. The other ranges only filter the list and need nothing.
        viewModelScope.launch {
            settings.overviewMinElevation.state.drop(1).collect {
                val current = _state.value
                // The My satellites widget applies the minimum too, so it is refreshed now, not at its next half hour
                if (current.mode == PassesMode.MINE) viewModelScope.launch { onDataChanged() }
                val ready = when (current.mode) {
                    PassesMode.ONE -> current.selectedCatnum != null
                    PassesMode.MINE -> SatelliteChoice.forSearch(_tles.value, settings.mySatellites.value).tles.isNotEmpty()
                }
                if (current.hoursAhead == 0 && ready && (current.header != null || current.calculating)) {
                    calculate(keepSelected = current.selectedPass)
                }
            }
        }
        // Editing the chosen list invalidates merged results in MINE mode (and refreshes the widget); ONE mode is untouched.
        viewModelScope.launch {
            settings.mySatellites.state.drop(1).collect {
                if (_state.value.mode == PassesMode.MINE) {
                    cancelAndClearResults()
                }
                viewModelScope.launch { onDataChanged() }
            }
        }
    }

    /** The satellite to keep selected across a reload: the current one, or before the first load the saved one. */
    private fun currentSelection(): Int? = _state.value.selectedCatnum ?: settings.selectedCatnum.value.takeIf { it > 0 }

    // ---- selections -------------------------------------------------------------------------------------------------

    fun selectSatellite(catnum: Int) {
        if (catnum !in tlesByCatnum) return
        settings.selectedCatnum.value = catnum
        // A selected pass belongs to one satellite; the sky view prefers it to the satellite, so leaving it selected
        // would show the old satellite's chart and Doppler frequencies after choosing another.
        _state.update {
            it.copy(
                selectedCatnum = catnum,
                selectedPassId = if (it.selectedPass?.catnum == catnum) it.selectedPassId else null,
            )
        }
        viewModelScope.launch { onDataChanged() }
    }

    fun setPassesMode(mode: PassesMode) {
        if (_state.value.mode == mode && settings.passesMode.value == mode) return
        settings.passesMode.value = mode
        cancelAndClearResults(newMode = mode)
        viewModelScope.launch { onDataChanged() }
    }

    /** @param hours 0 for "next pass only", otherwise 6, 12 or 24 */
    fun setHoursAhead(hours: Int) {
        settings.calcHoursAhead.value = hours // rejects values other than 0, 6, 12 or 24
        _state.update { it.copy(hoursAhead = hours) }
    }

    /** Sets the time to start looking from, or null to start from "now". */
    fun setStartTime(start: Instant?) {
        _state.update { it.copy(startTime = start) }
        // In My satellites mode the old-elements warning is measured from the start time, so it follows a new one
        if (_state.value.mode == PassesMode.MINE) {
            val stale = mergedStaleNow()
            _state.update { it.copy(staleSatellites = stale) }
        }
    }

    fun selectPass(id: String?) {
        _state.update { it.copy(selectedPassId = id, selectedAlwaysUpCatnum = null) }
    }

    fun selectAlwaysUp(catnum: Int?) {
        _state.update { it.copy(selectedPassId = null, selectedAlwaysUpCatnum = catnum) }
    }

    /**
     * Shows [pass] (from the overview) as if it had been chosen on the passes screen: in ONE mode selects its
     * satellite and calculates that satellite's passes from now; in MINE mode stays in MINE mode and recalculates the
     * merged list from now keeping [pass] selected. If the calculation does not include it (it starts beyond the
     * chosen range) it is added to the list, so the sky view always has it.
     */
    fun showPass(pass: PassSummary) {
        if (pass.catnum !in tlesByCatnum) return
        if (_state.value.mode == PassesMode.MINE) {
            _state.update {
                it.copy(
                    startTime = null,
                    passes = listOf(pass),
                    selectedPassId = pass.id,
                    selectedAlwaysUpCatnum = null,
                )
            }
            calculate(keepSelected = pass)
            return
        }
        selectSatellite(pass.catnum)
        if (_state.value.selectedCatnum != pass.catnum) return
        _state.update {
            it.copy(
                startTime = null,
                passes = listOf(pass),
                selectedPassId = pass.id,
                selectedAlwaysUpCatnum = null,
            )
        }
        calculate(keepSelected = pass)
    }

    // ---- pass calculation -------------------------------------------------------------------------------------------

    /** Calculates passes for the selected satellite (or all chosen satellites in MINE mode). A newer call replaces an older one. */
    fun calculate() = calculate(keepSelected = null)

    private fun calculate(keepSelected: PassSummary?) {
        val current = _state.value
        val lat = LocationText.toDegrees(settings.homeLat.value)
        val lon = LocationText.toDegrees(settings.homeLon.value)
        if (lat != null && lon != null && !HomeLocation.isSet(settings.homeLat.value, settings.homeLon.value)) {
            // Drop a calculation still running for the old location, so it cannot overwrite this state
            cancelAndClearResults()
            showFailure(PassHeader.LocationNotSet)
            return
        }
        if (lat == null || lon == null) {
            _state.update { it.copy(header = PassHeader.InvalidLocation) }
            return
        }
        val start = current.startTime ?: Instant.ofEpochMilli(clock())
        val hours = current.hoursAhead
        when (current.mode) {
            PassesMode.ONE -> calculateOne(current, lat, lon, start, hours, keepSelected)
            PassesMode.MINE -> calculateMerged(lat, lon, start, hours, keepSelected)
        }
    }

    private fun calculateOne(
        current: AppUiState,
        lat: Double,
        lon: Double,
        start: Instant,
        hours: Int,
        keepSelected: PassSummary?,
    ) {
        val tle = current.selectedCatnum?.let { tlesByCatnum[it] } ?: return

        calcJob?.cancel()
        // The library call cannot be interrupted, so a cancelled job only notices after it returns. Its finally block
        // must then leave `calculating` alone: by then a newer job owns the flag. Each job remembers the generation
        // it belongs to and only the newest clears the flag.
        val generation = ++calcGeneration
        _state.update { it.copy(calculating = true, calcDone = 0, calcTotal = 0) }
        calcJob = viewModelScope.launch(workDispatcher) {
            try {
                val minElevation = settings.overviewMinElevation.value
                val result = if (hours == 0 && minElevation > 0) {
                    // Next pass only, but only a pass that reaches the minimum: the search may go on past lower ones.
                    calculator.nextPassReaching(
                        tle, lat, lon, Date.from(start), minElevation, NO_PASS_SEARCH_HOURS, keepGoing = { isActive },
                    )
                } else {
                    calculator.calculate(tle, lat, lon, Date.from(start), hours)
                }
                ensureActive() // a newer calculation has replaced this one
                synchronized(resultLock) {
                    if (generation != calcGeneration) return@launch // or the location/mode changed meanwhile
                    val locator = IaruLocator(lat, lon).toMaidenhead()
                    when (result) {
                        is CalcResult.Passes -> {
                            rawPasses = result.passes.map { StoredPass(tle.catnum, tle.name, it) }
                            val calculated = result.passes.map { PassSummary.from(it, tle.catnum, tle.name) }
                            val (summaries, selected) = withPass(calculated, keepSelected)
                            _state.update {
                                it.copy(
                                    passes = summaries,
                                    alwaysUp = emptyList(),
                                    leftOutCount = 0,
                                    staleSatellites = emptyList(),
                                    // Only while this satellite is still the selected one: the user may have chosen another
                                    // while the calculation ran, and its sky view must not show this pass.
                                    selectedPassId = selected.takeIf { _ -> it.selectedCatnum == tle.catnum },
                                    selectedAlwaysUpCatnum = null,
                                    header = PassHeader.Predictions(tle.name, lat, lon, locator, hours, start),
                                )
                            }
                        }
                        is CalcResult.NoPassReaches -> {
                            rawPasses = emptyList()
                            _state.update {
                                it.copy(
                                    passes = listOfNotNull(keepSelected),
                                    alwaysUp = emptyList(),
                                    leftOutCount = 0,
                                    staleSatellites = emptyList(),
                                    selectedPassId = keepSelected?.id.takeIf { _ -> it.selectedCatnum == tle.catnum },
                                    selectedAlwaysUpCatnum = null,
                                    header = PassHeader.NoPassReaches(
                                        tle.name, lat, lon, locator, result.minElevationDeg, result.searchedHours,
                                    ),
                                )
                            }
                        }
                        CalcResult.NoPasses -> {
                            rawPasses = emptyList()
                            _state.update {
                                it.copy(
                                    passes = listOfNotNull(keepSelected),
                                    alwaysUp = emptyList(),
                                    leftOutCount = 0,
                                    staleSatellites = emptyList(),
                                    selectedPassId = keepSelected?.id.takeIf { _ -> it.selectedCatnum == tle.catnum },
                                    selectedAlwaysUpCatnum = null,
                                    header = PassHeader.NoPasses(tle.name, lat, lon, locator, NO_PASS_SEARCH_HOURS),
                                )
                            }
                        }
                        is CalcResult.Stationary -> showFailure(PassHeader.Stationary(tle.name, result.position))
                        CalcResult.BadElements -> showFailure(PassHeader.BadElements)
                        CalcResult.UnknownSatellite -> showFailure(PassHeader.UnknownSatellite)
                        is CalcResult.Error -> showFailure(PassHeader.Error(result.message))
                    }
                    saveOnePasses(tle)
                }
            } finally {
                if (generation == calcGeneration) {
                    _state.update {
                        it.copy(
                            calculating = false,
                            calculationsDone = if (keepSelected == null) it.calculationsDone + 1 else it.calculationsDone,
                        )
                    }
                }
            }
        }
    }

    private fun calculateMerged(
        lat: Double,
        lon: Double,
        start: Instant,
        hours: Int,
        keepSelected: PassSummary?,
    ) {
        val allTles = _tles.value
        val chosen = settings.mySatellites.value
        val selection = SatelliteChoice.forSearch(allTles, chosen)
        if (selection.tles.isEmpty() && keepSelected == null) return

        calcJob?.cancel()
        val generation = ++calcGeneration
        val total = selection.tles.size
        val startTimeAtCalc = _state.value.startTime
        _state.update { it.copy(calculating = true, calcDone = 0, calcTotal = total) }
        calcJob = viewModelScope.launch(workDispatcher) {
            try {
                val minElevation = settings.overviewMinElevation.value
                val merged = mergedCalculator.calculate(
                    allTles = allTles,
                    chosen = chosen,
                    latitude = lat,
                    longitude = lon,
                    start = start,
                    hoursAhead = hours,
                    minElevationDeg = minElevation,
                    noPassSearchHours = NO_PASS_SEARCH_HOURS,
                    onProgress = { done, count ->
                        if (generation == calcGeneration) {
                            _state.update { it.copy(calcDone = done, calcTotal = count) }
                        }
                    },
                )
                ensureActive()
                synchronized(resultLock) {
                    if (generation != calcGeneration) return@launch
                    // The selection as it is at the moment of publishing (worked out inside the atomic update, so a tap
                    // that lands meanwhile is not overwritten). keepSelected (a pass from All satellites, or the one
                    // selected when the minimum changed) is added to the list if missing, but only while it is still the
                    // selection. A card tapped meanwhile, or a pass selected before a fresh Calculate, is kept only if
                    // the new list has it: never added, so a new range or Next pass only is not widened by it.
                    val calculated = merged.passes.map { it.summary }
                    val header = when {
                        calculated.isNotEmpty() || keepSelected != null || merged.alwaysUp.isNotEmpty() ->
                            PassHeader.MergedPredictions
                        hours == 0 && minElevation > 0 && merged.anyBelowMinimum ->
                            PassHeader.MergedNoPassReaches(minElevation, NO_PASS_SEARCH_HOURS)
                        else -> PassHeader.MergedNoPasses(if (hours > 0) hours else NO_PASS_SEARCH_HOURS)
                    }
                    val published = _state.updateAndGet { cur ->
                        val latestPass = cur.selectedPass
                        val keepAlwaysUp = cur.selectedAlwaysUpCatnum
                        val movedOn = keepAlwaysUp != null || (latestPass != null && latestPass.id != keepSelected?.id)
                        val (summaries, selected) = if (!movedOn) {
                            withPass(calculated, keepSelected)
                        } else {
                            calculated to latestPass?.let { p -> sameIn(calculated, p)?.id }
                        }
                        cur.copy(
                            passes = summaries,
                            alwaysUp = merged.alwaysUp,
                            leftOutCount = merged.leftOutCount,
                            // For the start time on screen: it may have been changed while this calculation ran
                            staleSatellites = if (cur.startTime == startTimeAtCalc) merged.staleSatellites else mergedStaleFor(cur.startTime),
                            selectedPassId = selected,
                            selectedAlwaysUpCatnum = keepAlwaysUp
                                ?.takeIf { c -> selected == null && merged.alwaysUp.any { up -> up.catnum == c } },
                            header = header,
                        )
                    }
                    // Saved from the list as published, so a pass added by withPass (one opened from All satellites
                    // outside the range) is restored too
                    val raws = merged.passes.associate { it.summary.id to it.raw }
                    rawPasses = published.passes.map { StoredPass(it.catnum, it.satName, raws[it.id] ?: it.toSatPassTime()) }
                    saveMergedPasses(hours)
                }
            } finally {
                if (generation == calcGeneration) {
                    _state.update {
                        it.copy(
                            calculating = false,
                            calcDone = 0,
                            calcTotal = 0,
                            calculationsDone = if (keepSelected == null) it.calculationsDone + 1 else it.calculationsDone,
                        )
                    }
                }
            }
        }
    }

    /**
     * The chosen satellites whose elements are older than the stale limit, measured from the start time (or now), as a
     * merged calculation reports them; shown in My satellites mode before a calculation and after a restore too.
     */
    private fun mergedStaleNow(): List<String> = mergedStaleFor(_state.value.startTime)

    /** [mergedStaleNow] for a given start time (null: now). */
    private fun mergedStaleFor(startTime: Instant?): List<String> {
        val reference = startTime?.toEpochMilli() ?: clock()
        return MergedPassCalculator.staleNames(SatelliteChoice.forSearch(_tles.value, settings.mySatellites.value).tles, reference)
    }

    private fun cancelAndClearResults(newMode: PassesMode? = null) = synchronized(resultLock) {
        calcJob?.cancel()
        ++calcGeneration
        rawPasses = emptyList()
        passStore.clear()
        val stale = if ((newMode ?: _state.value.mode) == PassesMode.MINE) mergedStaleNow() else emptyList()
        _state.update {
            it.copy(
                mode = newMode ?: it.mode,
                passes = emptyList(),
                alwaysUp = emptyList(),
                leftOutCount = 0,
                staleSatellites = stale,
                selectedPassId = null,
                selectedAlwaysUpCatnum = null,
                header = null,
                calculating = false,
                calcDone = 0,
                calcTotal = 0,
            )
        }
    }

    /**
     * [passes] and the id to select for [extra]. The same pass calculated from a different start time can differ by a
     * few seconds, so a calculated pass that overlaps [extra] is taken to be it; otherwise [extra] is added.
     */
    private fun withPass(passes: List<PassSummary>, extra: PassSummary?): Pair<List<PassSummary>, String?> {
        if (extra == null) return passes to null
        val same = sameIn(passes, extra)
        return if (same != null) passes to same.id else (passes + extra).sortedBy { it.start } to extra.id
    }

    /** The pass in [passes] that is [pass] calculated again (same satellite, overlapping in time), if any. */
    private fun sameIn(passes: List<PassSummary>, pass: PassSummary): PassSummary? = passes.firstOrNull {
        it.catnum == pass.catnum && it.start.isBefore(pass.end) && pass.start.isBefore(it.end)
    }

    private fun showFailure(header: PassHeader) {
        rawPasses = emptyList()
        _state.update {
            it.copy(
                passes = emptyList(),
                alwaysUp = emptyList(),
                leftOutCount = 0,
                staleSatellites = emptyList(),
                selectedPassId = null,
                selectedAlwaysUpCatnum = null,
                header = header,
            )
        }
    }

    private fun saveOnePasses(tle: TLE) {
        try {
            passStore.save(
                StoredPasses(
                    catnum = tle.catnum,
                    satName = tle.name,
                    computedAtMillis = clock(),
                    hoursAhead = _state.value.hoursAhead,
                    mode = PassesMode.ONE,
                    entries = rawPasses,
                )
            )
        } catch (e: IOException) {
            // The saved list is a convenience; failing to save it loses nothing important.
        }
    }

    private fun saveMergedPasses(hoursAhead: Int) {
        try {
            passStore.save(StoredPasses.merged(clock(), hoursAhead, rawPasses))
        } catch (e: IOException) {
            // The saved list is a convenience; failing to save it loses nothing important.
        }
    }

    // ---- keps -------------------------------------------------------------------------------------------------------

    /**
     * Downloads [source] if the download rules allow, and reloads the satellite list when new elements arrive. The
     * repository keeps the existing elements on any failure.
     *
     * @param userRequested true for a menu choice, which also remembers the source and reports "already up to date"
     *   and failures; false for the automatic download, which only reports success
     */
    fun refreshKeps(source: KepsSource = settings.kepsSource.value, userRequested: Boolean = true) {
        viewModelScope.launch(ioDispatcher) { refreshKepsNow(source, userRequested) }
    }

    /** Refreshes all enabled multi-source providers (or falls back to single-source when aggregation is not wired). */
    fun refreshAllKeps(userRequested: Boolean = true) {
        if (aggregatedKeps != null) {
            viewModelScope.launch(ioDispatcher) { refreshAggregatedNow(userRequested) }
        } else {
            refreshKeps(settings.kepsSource.value, userRequested)
        }
    }

    /** Call when the screen becomes visible: picks up elements a background update has stored meanwhile. */
    fun onStart() {
        viewModelScope.launch(ioDispatcher) {
            val modified = currentKepsModified()
            // At start-up this can run before the first load has set the selection, so fall back to the saved one
            // (otherwise the first satellite in the list would replace it)
            val preferred = _state.value.selectedCatnum
                ?: settings.selectedCatnum.value.takeIf { it > 0 } ?: CatnumList.ISS
            if (modified != null && modified != kepsModified) reload(preferred)
        }
    }

    private fun currentKepsModified(): Long? =
        aggregatedKeps?.lastModifiedMillis() ?: keps.lastModifiedMillis()

    private fun refreshAggregatedNow(userRequested: Boolean) {
        val repo = aggregatedKeps ?: return
        _state.update { it.copy(downloadingKeps = true) }
        var appliedCompleted = false
        try {
            when (val result = repo.refresh(respectPermanentBackoff = !userRequested)) {
                is MultiProviderRefreshResult.Completed -> {
                    val preferred = settings.selectedCatnum.value.takeIf { it > 0 } ?: _state.value.selectedCatnum
                    val shown = synchronized(reloadLock) {
                        applyLoadedCatalogue(result.catalogue, result.aggregateVersion, result.aggregateModifiedMillis, preferred)
                        appliedCatalogue // null when a newer change replaced it with the single-source copy
                    }
                    appliedCompleted = true
                    // The message counts what is on screen; when the refresh was superseded by a legacy copy there is
                    // no aggregate to count, so no "updated" message is sent
                    if (shown != null) _events.trySend(
                        UiEvent.AggregatedKepsUpdated(
                            totalCount = shown.satellites.size,
                            providerResults = result.providerResults,
                            commonCount = shown.stats.commonToAllEnabled,
                            anyProviderFailed = result.anyProviderFailed,
                        )
                    )
                }
                is MultiProviderRefreshResult.AllFailed -> if (userRequested) {
                    val reason = result.persistenceError
                        ?: result.providerResults.mapNotNull { it.error }.distinct().joinToString("; ")
                            .ifEmpty { "All orbital data providers failed" }
                    _events.trySend(UiEvent.KepsFailed(reason))
                }
            }
        } finally {
            if (appliedCompleted) {
                _state.update { it.copy(downloadingKeps = false) }
            } else {
                val lastFailure = latestProviderFailure(repo)
                _state.update { it.copy(downloadingKeps = false, keps = it.keps?.copy(lastFailure = lastFailure)) }
            }
        }
    }

    private fun latestProviderFailure(repo: AggregatedKepsRepository): KepsStatus.Failure? {
        val failed = repo.loadProviderMetadata().values
            .filter { it.lastStatus == ProviderStatus.FAILED && it.lastError != null && it.lastAttemptMillis != null }
            .maxByOrNull { it.lastAttemptMillis!! }
            ?: return null
        return KepsStatus.Failure(failed.providerId, failed.lastAttemptMillis!!, failed.lastError!!)
    }

    private fun refreshKepsNow(source: KepsSource, userRequested: Boolean) {
        if (userRequested) {
            settings.kepsSource.value = source
            // Show the chosen source's stored copy now, before the (possibly slow, possibly failing) download. The
            // observer in init does the same for a change made elsewhere, but it runs on its own schedule; doing it here
            // as well makes the order certain.
            reload(currentSelection())
        }
        _state.update { it.copy(downloadingKeps = true) }
        try {
            when (val result = keps.refresh(source)) {
                is RefreshResult.Updated -> {
                    reload(_state.value.selectedCatnum)
                    _events.trySend(UiEvent.KepsUpdated(result.count))
                }
                // Nothing to download. The chosen source's stored copy is already showing: setting the source switched
                // to it (see init), so choosing a source never needs a download and is never locked out by the
                // two-hour rule.
                is RefreshResult.TooSoon -> if (userRequested) {
                    _events.trySend(UiEvent.KepsTooSoon(source, result.lastSuccessMillis, result.nextAllowedAtMillis))
                }
                // Failed: the stored copy of the chosen source if it has one, otherwise the list stays as it was
                is RefreshResult.Failed -> if (userRequested) {
                    val reason = when (val o = result.outcome) {
                        is DownloadOutcome.Transient -> o.reason
                        is DownloadOutcome.Permanent -> o.reason
                        DownloadOutcome.Success, DownloadOutcome.NotModified -> ""
                    }
                    _events.trySend(UiEvent.KepsFailed(reason))
                }
            }
        } finally {
            // The outcome (including a failure) is recorded by the repository; show it in the keps info.
            val lastFailure = keps.status().lastFailure
            _state.update { it.copy(downloadingKeps = false, keps = it.keps?.copy(lastFailure = lastFailure)) }
        }
    }

    private fun initialLoad() {
        // With no satellite saved yet, start on the ISS (or the first one if the elements lack it).
        val loaded = loadAndApply(settings.selectedCatnum.value.takeIf { it > 0 } ?: CatnumList.ISS)

        // Show the passes from the previous session, if any. Not while the location is unset (or not a number): up to
        // version 2.0.2 Calculate pass saved passes for the default 0, 0, and they must not appear under the "location
        // not set" banner. Delete them so they cannot come back once a location is set.
        if (!HomeLocation.isSet(settings.homeLat.value, settings.homeLon.value)) {
            passStore.clear()
        } else {
            val currentMode = settings.passesMode.value
            val lat = LocationText.toDegrees(settings.homeLat.value)
            val lon = LocationText.toDegrees(settings.homeLon.value)
            // A mode switch or a new chosen list while this runs (it is off the main thread) bumps the generation and
            // deletes the file; the restore then publishes nothing, so a stale list cannot reappear
            val restoreGeneration = calcGeneration
            passStore.load()?.let { stored -> synchronized(resultLock) {
                // Ignore a saved file from the other mode (Requirement 4.3), or one invalidated meanwhile.
                if (stored.mode == currentMode && restoreGeneration == calcGeneration && _state.value.mode == currentMode) {
                    // Passes that ended while the app was closed are not passes to come; a list with none left shows nothing
                    val now = clock()
                    val toCome = stored.entries.filter { e -> e.pass.endTime.time > now }
                    val restoredAlwaysUp = if (currentMode == PassesMode.MINE && lat != null && lon != null) {
                        MergedPassCalculator.alwaysUp(_tles.value, settings.mySatellites.value, lat, lon, Instant.ofEpochMilli(now))
                    } else {
                        emptyList()
                    }
                    rawPasses = toCome
                    val hasAnything = toCome.isNotEmpty() || restoredAlwaysUp.isNotEmpty()
                    val stale = if (currentMode == PassesMode.MINE) mergedStaleNow() else emptyList()
                    _state.update {
                        it.copy(
                            passes = toCome.map { e -> PassSummary.from(e.pass, e.catnum, e.satName) },
                            alwaysUp = restoredAlwaysUp,
                            staleSatellites = stale,
                            header = when {
                                !hasAnything -> null
                                currentMode == PassesMode.MINE -> PassHeader.RestoredMerged(Instant.ofEpochMilli(stored.computedAtMillis))
                                else -> PassHeader.Restored(stored.satName, Instant.ofEpochMilli(stored.computedAtMillis))
                            },
                        )
                    }
                }
            } }
        }

        // Until the first successful download only the elements shipped with the app (or a pre-aggregation cache) are
        // available, so fetch once when automatic updates are enabled (also retry if an existing aggregate has expired).
        if (aggregatedKeps != null) {
            if ((loaded.source != SOURCE_AGGREGATED || loaded.tles.isEmpty()) && settings.kepsUpdateInterval.value.isAutomatic) {
                refreshAggregatedNow(userRequested = false)
            }
        } else if (loaded.isBundled && settings.autoKepsRefresh.value) {
            refreshKepsNow(settings.kepsSource.value, userRequested = false)
        }
    }

    private fun reload(preferred: Int?) {
        loadAndApply(preferred)
    }

    /**
     * Reads the stored elements and shows them. Serialised: a reload for a change of source and one after a download
     * can be asked for at the same moment, and each reads the files afresh, so whichever runs last shows the latest.
     */
    private fun loadAndApply(preferred: Int?): LoadedKeps = synchronized(reloadLock) {
        loadAndApplyLocked(preferred)
    }

    private fun loadAndApplyLocked(preferred: Int?): LoadedKeps {
        // The modification time is read BEFORE the file: a write that lands in between leaves the content newer than
        // the time recorded, so the next onStart sees a different time and reloads (one spare reload), whereas reading
        // the time after could record a newer file's time against older content and never notice.
        val modified = aggregatedKeps?.lastModifiedMillis()
        val catalogue = aggregatedKeps?.loadCatalogue()
        if (catalogue != null) {
            return applyCatalogueLocked(catalogue, modified, preferred)
        }
        val legacyModified = currentKepsModified() // before the read, for the same reason as above
        val loaded = keps.load()
        kepsModified = legacyModified
        appliedCatalogue = null
        apply(loaded, preferred)
        return loaded
    }

    /**
     * Publishes an already-aggregated catalogue if no newer aggregate write/delete has occurred since [version] was
     * captured under `REFRESH_LOCK`; otherwise reloads from disk so concurrent updates always converge on the latest
     * persisted state.
     */
    internal fun applyLoadedCatalogue(
        catalogue: AggregatedCatalogue,
        version: Long,
        modifiedMillis: Long?,
        preferred: Int?,
    ): LoadedKeps = synchronized(reloadLock) {
        val repo = aggregatedKeps
        if (repo == null) {
            applyCatalogueLocked(catalogue, modifiedMillis, preferred)
        } else {
            // Expire what has expired since the catalogue was built (before the network fetches finished), as a reload
            // (loadCatalogue) would, so the two ways of showing a catalogue agree. Done before the check: the check
            // and the publication run with aggregate writes held off, so they should be short.
            val current = repo.activeNow(catalogue)
            repo.ifVersionIs(
                expected = version,
                onCurrent = { applyCatalogueLocked(current, modifiedMillis, preferred) },
                onSuperseded = { reloadAfterSupersededRefresh(repo, preferred) },
            )
        }
    }

    private fun reloadAfterSupersededRefresh(repo: AggregatedKepsRepository, preferred: Int?): LoadedKeps {
        val loaded = loadAndApplyLocked(preferred)
        if (loaded.source != SOURCE_AGGREGATED) {
            // The aggregate was removed after this refresh, so the single-source copy is showing. That legacy
            // copy has no provider failure state of its own, so this refresh's failures are applied here to
            // keep the banner visible
            val lastFailure = latestProviderFailure(repo)
            _state.update { it.copy(keps = it.keps?.copy(lastFailure = lastFailure)) }
        }
        return loaded
    }

    private fun applyCatalogueLocked(catalogue: AggregatedCatalogue, modifiedMillis: Long?, preferred: Int?): LoadedKeps {
        val tles = catalogue.satellites.mapNotNull { sat ->
            runCatching { TLE.fromElements(sat.elements) }.getOrNull()
        }
        kepsModified = modifiedMillis
        appliedCatalogue = catalogue
        applyAggregated(catalogue, tles, preferred)
        return LoadedKeps(tles, SOURCE_AGGREGATED, catalogue.aggregatedAtMillis)
    }

    private fun applyAggregated(catalogue: AggregatedCatalogue, tles: List<TLE>, preferred: Int?) {
        viewModelScope.launch { onDataChanged() }
        // Keep the first record per catnum (matching firstOrNull semantics) for O(1) lookups.
        val index = LinkedHashMap<Int, TLE>(tles.size)
        for (tle in tles) index.putIfAbsent(tle.catnum, tle)
        tlesByCatnum = index
        _tles.value = tles
        val items = catalogue.satellites
            .map { sat ->
                SatelliteItem(
                    catnum = sat.elements.catnum,
                    name = sat.elements.name,
                    epochMillis = sat.epochMillis,
                    providerId = sat.selectedProviderId,
                )
            }
            .sortedWith(SatelliteOrder.byName { it.name })
        val selected = items.firstOrNull { it.catnum == preferred }?.catnum ?: items.firstOrNull()?.catnum
        val current = _state.value
        val lostDisplayedOrActive = items.isEmpty() ||
            (current.selectedCatnum != null && current.selectedCatnum !in index) ||
            current.passes.any { it.catnum !in index } ||
            current.alwaysUp.any { it.catnum !in index } ||
            (current.calculating && current.satellites.any { it.catnum !in index })
        if (lostDisplayedOrActive) {
            cancelAndClearResults()
        }
        val stale = if (_state.value.mode == PassesMode.MINE) mergedStaleNow() else _state.value.staleSatellites
        val lastFailure = aggregatedKeps?.let(::latestProviderFailure)
        _state.update {
            it.copy(
                staleSatellites = if (items.isEmpty()) emptyList() else stale,
                loading = false,
                satellites = items,
                selectedCatnum = selected,
                keps = KepsInfo(
                    source = SOURCE_AGGREGATED,
                    fetchedAtMillis = catalogue.aggregatedAtMillis,
                    isBundled = false,
                    satelliteCount = items.size,
                    lastFailure = lastFailure,
                    enabledProviders = catalogue.enabledProviderIds,
                    commonCount = catalogue.stats.commonToAllEnabled,
                ),
            )
        }
    }


    private fun apply(loaded: LoadedKeps, preferred: Int?) {
        viewModelScope.launch { onDataChanged() }
        // Keep the first record per catnum (matching firstOrNull semantics) for O(1) lookups.
        val index = LinkedHashMap<Int, TLE>(loaded.tles.size)
        for (tle in loaded.tles) index.putIfAbsent(tle.catnum, tle)
        tlesByCatnum = index
        _tles.value = loaded.tles
        val items = loaded.tles
            .map { SatelliteItem(it.catnum, it.name, ElementAge.epochMillis(it)) }
            .sortedWith(SatelliteOrder.byName { it.name })
        val selected = items.firstOrNull { it.catnum == preferred }?.catnum ?: items.firstOrNull()?.catnum
        val stale = if (_state.value.mode == PassesMode.MINE) mergedStaleNow() else _state.value.staleSatellites
        _state.update {
            it.copy(
                staleSatellites = stale,
                loading = false,
                satellites = items,
                selectedCatnum = selected,
                keps = KepsInfo(
                    source = loaded.source,
                    fetchedAtMillis = loaded.fetchedAtMillis,
                    isBundled = loaded.isBundled,
                    satelliteCount = loaded.tles.size,
                    lastFailure = keps.status().lastFailure,
                ),
            )
        }
    }

    // ---- for the sky and map screens --------------------------------------------------------------------------------

    /** The elements for [catnum], or null if it is not in the current list. */
    fun tleFor(catnum: Int): TLE? = tlesByCatnum[catnum]

    /**
     * A new ground station at the home location, or null if the location in settings is not valid. Each caller gets
     * its own instance because the prediction code writes into it.
     */
    /**
     * Where the stationary satellite [catnum] sits now from the home location, for the Always up cards, which would
     * otherwise keep the reading from the time of the calculation. Null when it or the location is not available.
     */
    fun positionNow(catnum: Int, atMillis: Long = clock()): SatelliteMotion.FixedPosition? {
        val tle = tleFor(catnum) ?: return null
        val lat = LocationText.toDegrees(settings.homeLat.value) ?: return null
        val lon = LocationText.toDegrees(settings.homeLon.value) ?: return null
        return try {
            SatelliteMotion.fixedPosition(tle, lat, lon, java.util.Date(atMillis))
        } catch (e: RuntimeException) {
            null
        }
    }

    fun newGroundStation(): GroundStationPosition? {
        val lat = LocationText.toDegrees(settings.homeLat.value) ?: return null
        val lon = LocationText.toDegrees(settings.homeLon.value) ?: return null
        return GroundStationPosition(lat, lon, 0.0)
    }

    private companion object {
        /** How far ahead the "no passes found" message says it looked (as in the original app). */
        const val NO_PASS_SEARCH_HOURS = 24
        const val SOURCE_AGGREGATED = "AGGREGATED"
    }
}
