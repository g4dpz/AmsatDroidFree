// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.VerticalDivider
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uk.me.g4dpz.HamSatDroid.HamSatDroidApp
import uk.me.g4dpz.HamSatDroid.R
import uk.me.g4dpz.HamSatDroid.data.SettingsRepository
import uk.me.g4dpz.HamSatDroid.data.KepsSource
import uk.me.g4dpz.HamSatDroid.data.ProviderStatus
import uk.me.g4dpz.HamSatDroid.domain.AlwaysUpSatellite
import uk.me.g4dpz.HamSatDroid.domain.ElementAge
import uk.me.g4dpz.HamSatDroid.domain.PassFilter
import uk.me.g4dpz.HamSatDroid.domain.PassHeader
import uk.me.g4dpz.HamSatDroid.domain.PassSummary
import uk.me.g4dpz.HamSatDroid.domain.PassTiming
import uk.me.g4dpz.HamSatDroid.domain.PassesMode
import uk.me.g4dpz.HamSatDroid.domain.SatelliteMotion
import uk.me.g4dpz.HamSatDroid.domain.SatelliteChoice
import uk.me.g4dpz.HamSatDroid.ui.components.AlwaysUpPill
import uk.me.g4dpz.HamSatDroid.ui.components.ChooseSatellitesBanner
import uk.me.g4dpz.HamSatDroid.ui.components.DropdownField
import uk.me.g4dpz.HamSatDroid.ui.components.LocationNotSetBanner
import uk.me.g4dpz.HamSatDroid.ui.components.PassCountdownPill
import uk.me.g4dpz.HamSatDroid.ui.components.COUNTDOWN_TICK_MILLIS
import uk.me.g4dpz.HamSatDroid.ui.components.rememberActiveByEnd
import uk.me.g4dpz.HamSatDroid.ui.components.rememberTicker
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** The user guide on the project wiki (the old Google Sites page no longer exists). */
private const val HELP_URL = "https://github.com/g4dpz/AmsatDroidFree/wiki/Help"

/** The range choices, in the same order as the labels in `R.array.Times`. */
private val RANGE_HOURS = listOf(0, 6, 12, 24)

/** A message dialog raised by a keps event. */
private data class KepsDialog(val text: String)

/** What the passes screen needs to offer only the user's chosen satellites. */
data class SatelliteChoiceUi(
    val chosen: Set<Int>,
    /** Whether the "only the ISS is offered" banner shows. */
    val showPrompt: Boolean,
    val onChoose: () -> Unit,
    val onNotNow: () -> Unit,
)

/**
 * The main screen: the app bar, its menu and dialogs, and a body that depends on [layout]: the pass list alone, the
 * list beside the sky view, or the list beside the sky view and the map. Everything shown comes from [AppViewModel].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: AppViewModel,
    layout: WindowLayout,
    keepScreenOn: Boolean,
    onOpenPass: () -> Unit,
    onOpenMap: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenOverview: () -> Unit,
    onOpenPlanner: () -> Unit,
    /** Whether the home location is set; while it is not, the controls show the "set up" banner. */
    locationSet: Boolean,
    /** Opens the setup guide (menu item and banner). */
    onOpenSetup: () -> Unit,
    choice: SatelliteChoiceUi,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val formats = rememberDisplayFormats()
    val snackbar = remember { SnackbarHostState() }
    val alerts = rememberAlertController(snackbar)

    var menuOpen by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showStartPicker by remember { mutableStateOf(false) }
    var kepsDialog by remember { mutableStateOf<KepsDialog?>(null) }

    // One-off messages from the view model
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is UiEvent.KepsUpdated ->
                    snackbar.showSnackbar(resources.getQuantityString(R.plurals.keps_updated, event.satelliteCount, event.satelliteCount))
                is UiEvent.AggregatedKepsUpdated -> {
                    val parts = event.providerResults.map { r ->
                        val name = providerLabelRes(r.providerId)?.let { resources.getString(it) } ?: r.providerId
                        if (r.status == ProviderStatus.FAILED) {
                            resources.getString(R.string.keps_provider_count_failed, name)
                        } else {
                            resources.getString(R.string.keps_provider_count_ok, name, r.validCount)
                        }
                    } + if (event.commonCount > 0 && event.providerResults.size > 1) {
                        listOf(resources.getString(R.string.keps_common_count, event.commonCount))
                    } else {
                        emptyList()
                    }
                    val resId = if (event.anyProviderFailed) R.string.keps_aggregated_partial else R.string.keps_aggregated_updated
                    snackbar.showSnackbar(resources.getString(resId, event.totalCount, parts.joinToString(", ")))
                }
                is UiEvent.KepsTooSoon -> {
                    val sourceName = resources.getString(event.source.labelRes)
                    kepsDialog = KepsDialog(
                        if (event.lastSuccessMillis != null) {
                            resources.getString(
                                R.string.keps_too_soon, sourceName,
                                formats.dateTime(event.lastSuccessMillis), formats.dateTime(event.nextAllowedAtMillis),
                            )
                        } else {
                            resources.getString(
                                R.string.keps_too_soon_no_time, sourceName, formats.dateTime(event.nextAllowedAtMillis),
                            )
                        }
                    )
                }
                is UiEvent.KepsFailed -> kepsDialog = KepsDialog(resources.getString(R.string.keps_failed, event.reason))
            }
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.app_name)) },
                    actions = {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.menu_more))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_settings)) },
                                onClick = { menuOpen = false; onOpenSettings() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_setup_guide)) },
                                onClick = { menuOpen = false; onOpenSetup() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_overview)) },
                                enabled = state.satellites.isNotEmpty(),
                                onClick = { menuOpen = false; onOpenOverview() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_contact_planner)) },
                                enabled = state.satellites.isNotEmpty(),
                                onClick = { menuOpen = false; onOpenPlanner() },
                            )
                            if (layout != WindowLayout.DASHBOARD) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.menu_map_view)) },
                                    enabled = state.activeCatnum != null,
                                    onClick = { menuOpen = false; onOpenMap() },
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_update_keps)) },
                                onClick = { menuOpen = false; viewModel.refreshAllKeps() },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_help)) },
                                onClick = {
                                    menuOpen = false
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(HELP_URL)))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_about)) },
                                onClick = { menuOpen = false; showAbout = true },
                            )
                        }
                    },
                )
                if (state.downloadingKeps) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val onPassClick: (PassSummary) -> Unit = { pass ->
            viewModel.selectPass(pass.id)
            if (layout == WindowLayout.SINGLE_PANE) onOpenPass()
        }
        val onAlwaysUpClick: (AlwaysUpSatellite) -> Unit = { sat ->
            viewModel.selectAlwaysUp(sat.catnum)
            if (layout == WindowLayout.SINGLE_PANE) onOpenPass()
        }
        val onPassLongClick: (PassSummary) -> Unit = { pass -> alerts.toggle(pass) }
        val paneModifier = Modifier.padding(horizontal = 16.dp)
        when (layout) {
            WindowLayout.SINGLE_PANE -> PassesPane(
                viewModel, state, formats, alerts, highlightSelection = false,
                onChangeStartTime = { showStartPicker = true }, onPassClick = onPassClick, onAlwaysUpClick = onAlwaysUpClick,
                onPassLongClick = onPassLongClick,
                locationSet = locationSet, onOpenSetup = onOpenSetup, choice = choice,
                // The sky view of the satellite itself, for one with no pass to tap (a geostationary satellite).
                onOpenSky = onOpenPass,
                modifier = Modifier.fillMaxSize().padding(padding).then(paneModifier),
            )
            WindowLayout.TWO_PANE -> Row(Modifier.fillMaxSize().padding(padding)) {
                PassesPane(
                    viewModel, state, formats, alerts, highlightSelection = true,
                    onChangeStartTime = { showStartPicker = true }, onPassClick = onPassClick, onAlwaysUpClick = onAlwaysUpClick,
                    onPassLongClick = onPassLongClick,
                    locationSet = locationSet, onOpenSetup = onOpenSetup, choice = choice,
                    modifier = Modifier.weight(0.4f).fillMaxHeight().then(paneModifier),
                )
                VerticalDivider()
                SkyContent(
                    viewModel, state, keepScreenOn,
                    modifier = Modifier.weight(0.6f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp),
                )
            }
            WindowLayout.DASHBOARD -> Row(Modifier.fillMaxSize().padding(padding)) {
                PassesPane(
                    viewModel, state, formats, alerts, highlightSelection = true,
                    onChangeStartTime = { showStartPicker = true }, onPassClick = onPassClick, onAlwaysUpClick = onAlwaysUpClick,
                    onPassLongClick = onPassLongClick,
                    locationSet = locationSet, onOpenSetup = onOpenSetup, choice = choice,
                    modifier = Modifier.weight(0.3f).fillMaxHeight().then(paneModifier),
                )
                VerticalDivider()
                BoxWithConstraints(Modifier.weight(0.7f).fillMaxHeight()) {
                    val arrangement = DashboardLayout.choose(maxWidth.value, maxHeight.value)
                    val gap = DashboardLayout.GAP_DP.dp
                    if (arrangement == ChartArrangement.SIDE_BY_SIDE) {
                        Row(Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            SkyContent(
                                viewModel, state, keepScreenOn,
                                modifier = Modifier.weight(0.4f).fillMaxHeight().verticalScroll(rememberScrollState()),
                            )
                            MapContent(
                                viewModel, state, keepScreenOn,
                                modifier = Modifier.weight(0.6f).fillMaxHeight().verticalScroll(rememberScrollState()),
                            )
                        }
                    } else {
                        Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(gap),
                        ) {
                            MapContent(viewModel, state, keepScreenOn, Modifier.fillMaxWidth())
                            SkyContent(viewModel, state, keepScreenOn, Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }

    if (showStartPicker) {
        StartTimePicker(
            initial = state.startTime ?: Instant.now(),
            onDismiss = { showStartPicker = false },
            onSet = {
                showStartPicker = false
                viewModel.setStartTime(it)
            },
        )
    }

    kepsDialog?.let { dialog ->
        AlertDialog(
            onDismissRequest = { kepsDialog = null },
            text = { Text(dialog.text) },
            confirmButton = { TextButton(onClick = { kepsDialog = null }) { Text(stringResource(R.string.action_ok)) } },
        )
    }

    if (showAbout) AboutDialog(state.keps, formats, onDismiss = { showAbout = false })
}

/**
 * Satellite and range choices, the start time, the calculate button, and the list of passes.
 *
 * On a tall pane the controls stay pinned above a scrolling list. On a short one (a phone in landscape) pinned controls
 * would leave the list a single line, so the controls become the first item of one scrolling list; see
 * [PassesPaneLayout]. The two pickers stack when the pane is narrow, so their labels and names are not clipped.
 */
@Composable
private fun PassesPane(
    viewModel: AppViewModel,
    state: AppUiState,
    formats: DisplayFormats,
    alerts: AlertController,
    highlightSelection: Boolean,
    onChangeStartTime: () -> Unit,
    onPassClick: (PassSummary) -> Unit,
    onAlwaysUpClick: (AlwaysUpSatellite) -> Unit,
    onPassLongClick: (PassSummary) -> Unit,
    locationSet: Boolean,
    onOpenSetup: () -> Unit,
    choice: SatelliteChoiceUi,
    modifier: Modifier = Modifier,
    /** Opens the sky view of the selected satellite; null where the sky view is already beside the list. */
    onOpenSky: (() -> Unit)? = null,
) {
    BoxWithConstraints(modifier) {
        val minElevation by viewModel.minElevation.collectAsStateWithLifecycle()
        val settings = (LocalContext.current.applicationContext as HamSatDroidApp).settings
        val alertLeadMinutes by settings.alertLeadMinutes.state.collectAsStateWithLifecycle()
        // Kept as State<Long> rather than read here, so only each card's countdown pill recomposes every second.
        val tickerState = rememberTicker(COUNTDOWN_TICK_MILLIS)
        val passColors = passCardColors()
        val stackPickers = PassesPaneLayout.stackPickers(maxWidth.value)
        val shown = rememberShownPasses(state.passes, minElevation, state.selectedPassId, tickerState)
        val activePasses = shown.active
        val visible = shown.visible
        // The controls' height is measured, so pinned controls never leave the list too thin to scroll; they are the
        // same height in both arrangements, so switching does not change the measure. The banner is counted as before.
        val density = LocalDensity.current
        val calculatingNow by rememberUpdatedState(state.calculating)
        // Measured afresh when the pane is resized (rotation, a fold, split screen)
        // Saved across navigation, so coming back from a pass opens in the right arrangement at once, not pinned for a
        // frame (which would move the restored scroll position)
        var controlsHeightDp by rememberSaveable(maxWidth.value, maxHeight.value) { mutableFloatStateOf(0f) }
        // One list state for both arrangements, so switching between them keeps the scroll position
        val listState = rememberLazyListState()
        // A finished calculation shows its list from the top, also for the same satellite or when the old and new
        // lists share keys (Requirement 3.2): the list state would otherwise keep the old scroll position. A counter
        // is watched, not the calculating flag, so a calculation too quick for the screen to see is not missed; its
        // value when the screen is composed (a list restored at start-up, coming back from a pass, or after Android
        // recreated the app, when the counter starts again from 0) does not count, so `remember`, not saved.
        val calculationsSeen = remember { mutableIntStateOf(state.calculationsDone) }
        LaunchedEffect(state.calculationsDone) {
            if (state.calculationsDone != calculationsSeen.intValue) {
                calculationsSeen.intValue = state.calculationsDone
                listState.scrollToItem(0)
            }
        }
        val scrollWholePane = PassesPaneLayout.scrollWholePane(maxHeight.value, controlsHeightDp) ||
            (state.mode == PassesMode.ONE && choice.showPrompt)
        // Switching from pinned controls to one scrolling list puts the controls in as its first item, and the list
        // state keeps the item that was at the top in place, so a list that was at its top would open with the
        // controls scrolled off. Then it goes to the very top instead; a list the user had scrolled keeps its place.
        // Only a real switch counts, not the first composition.
        var wasWholePane by remember { mutableStateOf(scrollWholePane) }
        LaunchedEffect(scrollWholePane) {
            if (scrollWholePane && !wasWholePane &&
                listState.firstVisibleItemIndex == 1 && listState.firstVisibleItemScrollOffset == 0
            ) {
                listState.scrollToItem(0)
            }
            wasWholePane = scrollWholePane
        }
        val controls: @Composable () -> Unit = {
            // Not measured while calculating: the progress bar and its "n of m" line come and go with a calculation, and
            // must not switch the pane between pinned controls and one scrolling list under the user's finger
            Box(Modifier.onSizeChanged { if (!calculatingNow) controlsHeightDp = with(density) { it.height.toDp().value } }) {
                PassesControls(
                    viewModel, state, formats, stackPickers, minElevation, onChangeStartTime, locationSet, onOpenSetup, onOpenSky, choice,
                )
            }
        }
        val passes: LazyListScope.() -> Unit = {
            if (state.mode == PassesMode.MINE && state.alwaysUp.isNotEmpty()) {
                item(key = "always-up-title") {
                    Text(
                        stringResource(R.string.passes_always_up_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                items(state.alwaysUp, key = { "always-up-${it.catnum}" }) { sat ->
                    // The reading is worked out again each minute, as the Overview's Up now rows are, so it is "now"
                    val minute by remember { derivedStateOf { tickerState.value / 60_000L } }
                    val live = remember(sat.catnum, minute) { viewModel.positionNow(sat.catnum) }
                    AlwaysUpCard(
                        position = live ?: sat.position,
                        sat = sat,
                        formats = formats,
                        passColors = passColors,
                        selected = highlightSelection && state.selectedAlwaysUpCatnum == sat.catnum,
                        onClick = { onAlwaysUpClick(sat) },
                    )
                }
            }
            if ((state.hoursAhead > 0 || state.header is PassHeader.Restored || state.header is PassHeader.RestoredMerged) &&
                minElevation > 0 && activePasses.isNotEmpty() &&
                activePasses.none { it.maxElevationDeg >= minElevation }
            ) {
                item(key = "none-reach-minimum") {
                    Text(
                        stringResource(R.string.passes_none_reach_minimum, minElevation),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(visible, key = { it.id }) { pass ->
                PassCard(
                    pass, formats,
                    leadMinutes = alertLeadMinutes,
                    tickerState = tickerState,
                    passColors = passColors,
                    selected = highlightSelection && pass.id == state.selectedPassId,
                    hasAlert = alerts.hasAlert(pass),
                    onClick = { onPassClick(pass) },
                    onLongClick = { onPassLongClick(pass) },
                    satName = pass.satName.takeIf { state.mode == PassesMode.MINE },
                    belowMinimum = minElevation.takeIf { PassFilter.isBelowMinimum(pass, it) },
                )
            }
        }

        if (scrollWholePane) {
            LazyColumn(Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "controls") { controls() }
                passes()
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(PassesPaneLayout.PINNED_GAP_DP.dp)) {
                controls()
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) { passes() }
            }
        }
    }
}

/** The part of the passes pane above the list: mode switch, pickers, start time, Calculate, warnings and the heading. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PassesControls(
    viewModel: AppViewModel,
    state: AppUiState,
    formats: DisplayFormats,
    stackPickers: Boolean,
    minElevation: Int,
    onChangeStartTime: () -> Unit,
    locationSet: Boolean,
    onOpenSetup: () -> Unit,
    onOpenSky: (() -> Unit)?,
    choice: SatelliteChoiceUi,
) {
    val chosenInElements = remember(state.satellites, choice.chosen) {
        state.satellites.filter { it.catnum in choice.chosen }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Until a home location is set nothing can be calculated; say so at the top, with the way to fix it.
        if (!locationSet) LocationNotSetBanner(onSetUp = onOpenSetup)
        // Mode switch (M1): One satellite (default, 2.4.0 behaviour) or My satellites (merged list). In a narrow pane
        // (the tablet's two-pane list, about 220 dp) the tick and the label did not fit and "My satellites" was cut
        // off, so there the tick is left out and a label may wrap onto a second line.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val narrow = maxWidth < PassesPaneLayout.NARROW_MODE_SWITCH_BELOW_DP.dp
            val label: @Composable (Int) -> Unit = { res ->
                Text(stringResource(res), textAlign = TextAlign.Center, maxLines = if (narrow) 2 else 1)
            }
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = state.mode == PassesMode.ONE,
                    onClick = { viewModel.setPassesMode(PassesMode.ONE) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    icon = { if (!narrow) SegmentedButtonDefaults.Icon(state.mode == PassesMode.ONE) },
                ) { label(R.string.passes_mode_one) }
                SegmentedButton(
                    selected = state.mode == PassesMode.MINE,
                    onClick = { viewModel.setPassesMode(PassesMode.MINE) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    icon = { if (!narrow) SegmentedButtonDefaults.Icon(state.mode == PassesMode.MINE) },
                ) { label(R.string.passes_mode_mine) }
            }
        }
        val rangeLabels = stringArrayResource(R.array.Times)
        val rangePicker: @Composable (Modifier) -> Unit = { pickerModifier ->
            DropdownField(
                label = stringResource(R.string.passes_range_label),
                options = RANGE_HOURS,
                selected = state.hoursAhead,
                optionLabel = { rangeLabels.getOrElse(RANGE_HOURS.indexOf(it)) { it.toString() } },
                onSelected = viewModel::setHoursAhead,
                modifier = pickerModifier,
            )
        }
        // The same minimum elevation as the All satellites screen: a pass is listed only if it reaches it.
        val minElevationPicker: @Composable (Modifier) -> Unit = { pickerModifier ->
            DropdownField(
                label = stringResource(R.string.overview_min_elevation),
                options = SettingsRepository.OVERVIEW_MIN_ELEVATION_CHOICES,
                selected = minElevation,
                optionLabel = { stringResource(R.string.overview_degrees_option, it) },
                onSelected = viewModel::setMinElevation,
                modifier = pickerModifier,
            )
        }
        if (state.mode == PassesMode.MINE) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = when {
                        choice.chosen.isEmpty() -> stringResource(R.string.scope_none_chosen)
                        chosenInElements.isEmpty() -> stringResource(R.string.scope_none_present)
                        chosenInElements.size <= 3 -> chosenInElements.joinToString(", ") { it.name }
                        else -> stringResource(
                            R.string.passes_chosen_and_more,
                            chosenInElements.take(3).joinToString(", ") { it.name },
                            chosenInElements.size - 3,
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = choice.onChoose) {
                    Text(stringResource(if (chosenInElements.isEmpty()) R.string.settings_choose_satellites else R.string.scope_change))
                }
            }
            if (stackPickers) {
                rangePicker(Modifier.fillMaxWidth())
                minElevationPicker(Modifier.fillMaxWidth())
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    rangePicker(Modifier.weight(1f))
                    minElevationPicker(Modifier.weight(1f))
                }
            }
        } else {
            val offeredSatellites = remember(state.satellites, choice.chosen, state.selectedCatnum) {
                SatelliteChoice.offered(state.satellites, choice.chosen, state.selectedCatnum)
            }
            val satellitePicker: @Composable (Modifier) -> Unit = { pickerModifier ->
                DropdownField(
                    label = stringResource(R.string.passes_satellite_label),
                    options = offeredSatellites,
                    selected = state.selectedSatellite,
                    optionLabel = { it.name },
                    onSelected = { viewModel.selectSatellite(it.catnum) },
                    modifier = pickerModifier,
                    enabled = !state.loading,
                    footerLabel = stringResource(R.string.picker_choose_satellites),
                    onFooter = choice.onChoose,
                )
            }
            if (stackPickers) {
                satellitePicker(Modifier.fillMaxWidth())
                rangePicker(Modifier.fillMaxWidth())
                minElevationPicker(Modifier.fillMaxWidth())
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    satellitePicker(Modifier.weight(1f))
                    rangePicker(Modifier.weight(1f))
                    minElevationPicker(Modifier.weight(1f))
                }
            }
            if (choice.showPrompt) ChooseSatellitesBanner(onChoose = choice.onChoose, onNotNow = choice.onNotNow)
        }
        // The start time gets a line of its own and the buttons sit below it. In one row the buttons took the width
        // they needed and squeezed the text into a narrow column (one or two characters a line on a phone with a
        // larger font). The buttons wrap onto a further line when even they do not fit side by side.
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = state.startTime?.let { stringResource(R.string.passes_starting_at, formats.dateTime(it)) }
                    ?: stringResource(R.string.passes_starting_now),
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onChangeStartTime) { Text(stringResource(R.string.passes_change_start_time)) }
                if (state.startTime != null) {
                    TextButton(onClick = { viewModel.setStartTime(null) }) {
                        Text(stringResource(R.string.passes_use_current_time))
                    }
                }
            }
        }

        val canCalculate = if (state.mode == PassesMode.MINE) chosenInElements.isNotEmpty() else state.selectedCatnum != null
        FlowRow(
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = viewModel::calculate, enabled = canCalculate && !state.calculating) {
                Text(stringResource(R.string.passes_calculate))
            }
            // Where the sky view opens from a pass card, a satellite with no passes (a geostationary one such as QO-100)
            // would have no way in; this opens the sky view of the selected satellite itself (ONE mode only; in MINE
            // mode stationary satellites have Always up cards).
            if (onOpenSky != null && state.mode == PassesMode.ONE) {
                OutlinedButton(onClick = onOpenSky, enabled = state.selectedCatnum != null) {
                    Text(stringResource(R.string.passes_sky_view))
                }
            }
            if (state.calculating && state.calcTotal == 0) CircularProgressIndicator(modifier = Modifier.padding(4.dp))
        }
        if (state.calculating && state.calcTotal > 0) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator(
                    progress = { state.calcDone.toFloat() / state.calcTotal },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    pluralStringResource(R.plurals.overview_progress, state.calcTotal, state.calcDone, state.calcTotal),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        // Satellite provenance & stale-element warning (Section 12.5 & 12.6)
        if (state.mode == PassesMode.ONE) {
            state.selectedSatellite?.let { sat ->
                sat.providerId?.let { pid ->
                    val providerLabel = providerShortLabelRes(pid)?.let { stringResource(it) } ?: pid
                    Text(
                        stringResource(
                            R.string.passes_satellite_provenance,
                            sat.name,
                            providerLabel,
                            formats.dateTime(sat.epochMillis),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val reference = state.startTime?.toEpochMilli() ?: System.currentTimeMillis()
                ElementAge.staleDays(sat.epochMillis, reference)?.let { days ->
                    Text(
                        pluralStringResource(R.plurals.passes_elements_stale, days, sat.name, days),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        } else {
            if (state.staleSatellites.isNotEmpty()) {
                val names = state.staleSatellites.take(3).joinToString(", ")
                val staleText = if (state.staleSatellites.size <= 3) {
                    stringResource(R.string.passes_merged_stale, names)
                } else {
                    stringResource(R.string.passes_merged_stale_and_more, names, state.staleSatellites.size - 3)
                }
                Text(staleText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            if (state.leftOutCount > 0) {
                Text(
                    pluralStringResource(R.plurals.passes_merged_left_out, state.leftOutCount, state.leftOutCount),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        when {
            state.loading -> Text(stringResource(R.string.passes_loading))
            state.header != null -> {
                // A fresh calculation needs no paragraph: the satellite, the range and the start time are in the controls
                if (state.header !is PassHeader.Predictions && state.header !is PassHeader.MergedPredictions) {
                    Text(state.header.text(formats), style = MaterialTheme.typography.bodyMedium)
                }
                if (minElevation > 0 && (
                        state.header is PassHeader.Predictions || state.header is PassHeader.MergedPredictions ||
                            state.header is PassHeader.Restored || state.header is PassHeader.RestoredMerged
                        )
                ) {
                    Text(
                        stringResource(R.string.passes_min_elevation_filter, minElevation),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            state.mode == PassesMode.MINE && chosenInElements.isNotEmpty() ->
                Text(stringResource(R.string.passes_none_yet_mine), style = MaterialTheme.typography.bodyMedium)
            state.mode == PassesMode.ONE ->
                Text(stringResource(R.string.passes_none_yet), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun AlwaysUpCard(
    sat: AlwaysUpSatellite,
    formats: DisplayFormats,
    passColors: PassCardColors,
    selected: Boolean,
    onClick: () -> Unit,
    /** Where it is now; the calculation's reading when not known. */
    position: SatelliteMotion.FixedPosition = sat.position,
) {
    val style = passColors.visible
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = passCardColorsFor(style),
        border = passCardBorder(style, selected, MaterialTheme.colorScheme.primary),
    ) {
        Row(
            modifier = Modifier.padding(12.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                sat.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(
                        R.string.overview_az_el,
                        formats.integer(position.azimuthDeg),
                        formats.integer(position.elevationDeg),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                AlwaysUpPill(passColors)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PassCard(
    pass: PassSummary,
    formats: DisplayFormats,
    leadMinutes: Int,
    tickerState: State<Long>,
    passColors: PassCardColors,
    selected: Boolean,
    hasAlert: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    /** Satellite name shown in the card header in [PassesMode.MINE]; null in [PassesMode.ONE] (M3). */
    satName: String? = null,
    /** The minimum elevation this pass is below, when it is listed only because it is selected; else null. */
    belowMinimum: Int? = null,
) {
    // Recomputes the card tint only when the pass crosses a timing boundary (LATER -> SOON -> VISIBLE -> ENDED).
    val timing by remember(pass.start, pass.end, leadMinutes) {
        derivedStateOf { PassTiming.at(pass.start, pass.end, Instant.ofEpochMilli(tickerState.value), leadMinutes) }
    }
    val style = passColors.forTiming(timing)
    Card(
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick),
        colors = passCardColorsFor(style),
        border = passCardBorder(style, selected, MaterialTheme.colorScheme.primary),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // In ONE mode a grey card further ahead than the alert lead time has no pill (only the bell, if any).
            // In MINE mode the header row always shows the satellite name on the left, with pill and bell on the right.
            if (satName != null || timing.hasPill || hasAlert) Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (satName != null) {
                    Text(
                        satName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (timing.hasPill) PassCountdownPill(pass.start, pass.end, leadMinutes, tickerState, passColors)
                else if (satName == null) Spacer(Modifier.weight(1f))
                if (satName == null && timing.hasPill && hasAlert) Spacer(Modifier.weight(1f))
                if (hasAlert) {
                    Icon(
                        Icons.Filled.Notifications,
                        contentDescription = stringResource(R.string.alert_bell),
                        tint = style.content,
                    )
                }
            }
            for (line in pass.lines(formats)) Text(line, style = MaterialTheme.typography.bodyMedium)
            if (belowMinimum != null) {
                Text(
                    stringResource(R.string.pass_below_minimum, belowMinimum),
                    style = MaterialTheme.typography.bodySmall,
                    color = style.content.copy(alpha = 0.78f),
                )
            }
        }
    }
}

/** Two steps: pick the date, then the time. The result is in the device's time zone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StartTimePicker(initial: Instant, onDismiss: () -> Unit, onSet: (Instant) -> Unit) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    val initialLocal = LocalDateTime.ofInstant(initial, zone)
    // The date picker works in UTC midnight milliseconds of the chosen calendar day.
    val dateState = rememberDatePickerState(
        initialSelectedDateMillis = initialLocal.toLocalDate().atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
    )
    val timeState = rememberTimePickerState(
        initialHour = initialLocal.hour, initialMinute = initialLocal.minute,
        is24Hour = DateFormat.is24HourFormat(context),
    )
    var step by remember { mutableIntStateOf(0) }

    if (step == 0) {
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(onClick = { step = 1 }, enabled = dateState.selectedDateMillis != null) {
                    Text(stringResource(R.string.picker_next))
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        ) { DatePicker(state = dateState) }
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) { TimePicker(state = timeState) }
            },
            confirmButton = {
                TextButton(onClick = {
                    val day = Instant.ofEpochMilli(dateState.selectedDateMillis ?: 0L).atZone(ZoneOffset.UTC).toLocalDate()
                    val local = LocalDateTime.of(day, java.time.LocalTime.of(timeState.hour, timeState.minute))
                    onSet(local.atZone(zone).toInstant())
                }) { Text(stringResource(R.string.picker_set)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
fun AboutDialog(keps: KepsInfo?, formats: DisplayFormats, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val version = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
        } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
            ""
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.about_dismiss)) } },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.about_version, version), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.AboutString).trimIndent().trim(), style = MaterialTheme.typography.bodyMedium)
                if (keps != null) {
                    Text(
                        when {
                            keps.isBundled -> stringResource(R.string.about_keps_bundled)
                            keps.enabledProviders.isNotEmpty() -> {
                                val providersText = keps.enabledProviders.joinToString(" + ") { id ->
                                    providerLabelRes(id)?.let { resources.getString(it) } ?: id
                                }
                                stringResource(
                                    R.string.about_keps_aggregated,
                                    providersText,
                                    keps.fetchedAtMillis?.let { formats.dateTime(it) } ?: "",
                                    keps.satelliteCount,
                                )
                            }
                            else -> {
                                val source = KepsSource.entries.firstOrNull { it.key == keps.source }
                                    ?.let { stringResource(it.labelRes) } ?: keps.source
                                pluralStringResource(
                                    R.plurals.about_keps_downloaded, keps.satelliteCount,
                                    source, keps.fetchedAtMillis?.let { formats.dateTime(it) } ?: "", keps.satelliteCount,
                                )
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    keps.lastFailure?.let {
                        Text(
                            stringResource(R.string.about_keps_failure, formats.dateTime(it.millis), it.reason),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Text(stringResource(R.string.about_transponder_db), style = MaterialTheme.typography.bodySmall)
            }
        },
    )
}

/** The passes the list shows: [active] (not finished) and, of those, [visible] (reaching the minimum, or selected). */
internal data class ShownPasses(val active: List<PassSummary>, val visible: List<PassSummary>)

/**
 * Works out [ShownPasses] for the passes list. A pass that finishes while the list is open leaves it: the clock is
 * checked on each tick of [tickerState], and the result changes (and the list redraws) only when a pass leaves.
 * Every input is a key, so a new calculation, a cleared list or a new minimum shows at once; a block that kept
 * reading the first list it saw left the screen stale until it was rebuilt (fixed in 8900c20, guarded by
 * `ShownPassesComposeTest`).
 */
@Composable
internal fun rememberShownPasses(
    passes: List<PassSummary>,
    minElevation: Int,
    selectedPassId: String?,
    tickerState: State<Long>,
): ShownPasses {
    // A pass leaves at its end, to the millisecond, as PassSummary.isOver says (see rememberActiveByEnd for the rule)
    val active = rememberActiveByEnd(passes, tickerState) { it.end }
    return remember(active, minElevation, selectedPassId) {
        ShownPasses(active, PassFilter.visible(active, minElevation, selectedPassId))
    }
}
