// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uk.me.g4dpz.HamSatDroid.HamSatDroidApp
import uk.me.g4dpz.HamSatDroid.R
import uk.me.g4dpz.HamSatDroid.data.SettingsRepository
import uk.me.g4dpz.HamSatDroid.domain.OverviewRows
import uk.me.g4dpz.HamSatDroid.domain.PassSummary
import uk.me.g4dpz.HamSatDroid.domain.PassTiming
import uk.me.g4dpz.HamSatDroid.domain.UpNowRow
import uk.me.g4dpz.HamSatDroid.ui.components.AlwaysUpPill
import uk.me.g4dpz.HamSatDroid.ui.components.DropdownField
import uk.me.g4dpz.HamSatDroid.ui.components.PassCountdownPill
import uk.me.g4dpz.HamSatDroid.ui.components.COUNTDOWN_TICK_MILLIS
import uk.me.g4dpz.HamSatDroid.ui.components.rememberTicker
import java.time.Instant

/**
 * Every satellite at once: those up now (with where to point) and the passes coming up in the next hours, sorted by
 * AOS. Rows appear as each satellite's calculation finishes. Tapping a row shows that pass in the sky view.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverviewScreen(
    viewModel: OverviewViewModel,
    onOpenPass: (PassSummary) -> Unit,
    onBack: () -> Unit,
    /** Opens the setup guide; offered while no home location is set. */
    onOpenSetup: () -> Unit,
    /** Opens the "Choose satellites" screen. */
    onChooseSatellites: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val upNow by viewModel.upNow.collectAsStateWithLifecycle()
    val settings = (LocalContext.current.applicationContext as HamSatDroidApp).settings
    val alertLeadMinutes by settings.alertLeadMinutes.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val alerts = rememberAlertController(snackbar)
    val tickerState = rememberTicker(COUNTDOWN_TICK_MILLIS)
    
    val formats = rememberDisplayFormats()
    val passColors = passCardColors()
    // Memoised so composition doesn't rebuild the Up-now filter and sorted list on every redraw.
    val upNowRows = remember(upNow, state.results) { upNow.filter { it.catnum in state.results } }
    val upNowShown = remember(upNowRows) { upNowRows.mapTo(HashSet()) { it.catnum } }
    val sortedUpcoming = remember(state.results, state.minElevation) {
        OverviewRows.sortedUpcoming(state.results.values, state.minElevation)
    }
    // Checked each second, redrawing only when a pass ends or moves under Up now, without re-sorting.
    val upcoming by remember(sortedUpcoming, upNowShown) {
        derivedStateOf {
            val now = Instant.ofEpochMilli(tickerState.value)
            sortedUpcoming.filterNot { it.isOver(now) || (it.isInProgress(now) && it.catnum in upNowShown) }
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.overview_title)) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    },
                    actions = {
                        IconButton(onClick = viewModel::refresh, enabled = !state.calculating) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.overview_refresh))
                        }
                    },
                )
                if (state.calculating && state.total > 0) {
                    LinearProgressIndicator(
                        progress = { state.done.toFloat() / state.total },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "controls") {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    DropdownField(
                        label = stringResource(R.string.overview_window),
                        options = SettingsRepository.OVERVIEW_HOUR_CHOICES,
                        selected = state.hours,
                        optionLabel = { stringResource(R.string.overview_hours_option, it) },
                        onSelected = viewModel::setHours,
                        modifier = Modifier.weight(1f),
                    )
                    DropdownField(
                        label = stringResource(R.string.overview_min_elevation),
                        options = SettingsRepository.OVERVIEW_MIN_ELEVATION_CHOICES,
                        selected = state.minElevation,
                        optionLabel = { stringResource(R.string.overview_degrees_option, it) },
                        onSelected = viewModel::setMinElevation,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            item(key = "status") {
                Text(
                    text = when {
                        !state.locationValid -> stringResource(R.string.overview_no_location)
                        state.calculating -> pluralStringResource(R.plurals.overview_progress, state.total, state.done, state.total)
                        state.elapsedMillis != null -> pluralStringResource(
                            R.plurals.overview_done, state.total, state.total, formats.oneDecimal(state.elapsedMillis!! / 1000.0),
                        )
                        else -> ""
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            if (!state.locationValid) {
                item(key = "set-up") { Button(onClick = onOpenSetup) { Text(stringResource(R.string.banner_set_up)) } }
            }
            // Which satellites these are, and the way to change them; with none to calculate, say why and stop here.
            item(key = "scope") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        when {
                            state.chosenCount == 0 -> stringResource(R.string.scope_none_chosen)
                            state.foundCount == 0 -> stringResource(R.string.scope_none_present)
                            else -> pluralStringResource(R.plurals.scope_showing, state.foundCount, state.foundCount)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onChooseSatellites) {
                        Text(stringResource(if (state.foundCount == 0) R.string.settings_choose_satellites else R.string.scope_change))
                    }
                }
            }
            if (state.foundCount == 0) return@LazyColumn
            item(key = "up-now-title") { SectionHeading(stringResource(R.string.overview_up_now)) }
            if (upNowRows.isEmpty()) {
                item(key = "up-now-none") {
                    Text(stringResource(R.string.overview_none_up), style = MaterialTheme.typography.bodyMedium)
                }
            }
            // The up-now rows refresh every few seconds; until then, drop any satellite no longer in the results
            items(upNowRows, key = { "now-${it.catnum}" }) { row ->
                UpNowCard(
                    row, alertLeadMinutes, tickerState, passColors, formats,
                    hasAlert = row.pass?.let { alerts.hasAlert(it) } ?: false,
                    onClick = row.pass?.let { pass -> { onOpenPass(pass) } },
                    // The pass in progress is shown here only, so its alert is set and cleared here, as in the list
                    onLongClick = row.pass?.let { pass -> { alerts.toggle(pass) } },
                )
            }

            item(key = "upcoming-title") {
                SectionHeading(stringResource(R.string.overview_upcoming, state.hours))
            }
            if (upcoming.isEmpty() && !state.calculating) {
                item(key = "upcoming-none") {
                    Text(stringResource(R.string.overview_none_upcoming), style = MaterialTheme.typography.bodyMedium)
                }
            }
            items(upcoming, key = { it.id }) { pass ->
                UpcomingCard(
                    pass, alertLeadMinutes, tickerState, passColors, formats, hasAlert = alerts.hasAlert(pass),
                    onClick = { onOpenPass(pass) }, onLongClick = { alerts.toggle(pass) },
                )
            }
        }
    }
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UpNowCard(
    row: UpNowRow,
    leadMinutes: Int,
    tickerState: State<Long>,
    passColors: PassCardColors,
    formats: DisplayFormats,
    hasAlert: Boolean,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
) {
    // The card follows the same clock as its pill, so it greys out with "Ended" until the next refresh drops the row;
    // a stationary satellite (no pass) is always up
    val pass = row.pass
    val timing by remember(pass, leadMinutes) {
        derivedStateOf {
            pass?.let { PassTiming.at(it.start, it.end, Instant.ofEpochMilli(tickerState.value), leadMinutes) } ?: PassTiming.VISIBLE
        }
    }
    val style = passColors.forTiming(timing)
    Card(
        modifier = Modifier.fillMaxWidth().let {
            if (onClick != null) it.combinedClickable(onClick = onClick, onLongClick = onLongClick) else it
        },
        colors = passCardColorsFor(style),
        border = passCardBorder(style, selected = false, selectedColor = MaterialTheme.colorScheme.primary),
    ) {
        Row(
            modifier = Modifier.padding(12.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(row.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (hasAlert) {
                Icon(
                    Icons.Filled.Notifications,
                    contentDescription = stringResource(R.string.alert_bell),
                    tint = style.content,
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(
                        R.string.overview_az_el,
                        formats.integer(row.position.azimuth), formats.integer(row.position.elevation),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (pass != null) {
                    PassCountdownPill(pass.start, pass.end, leadMinutes, tickerState, passColors)
                } else {
                    AlwaysUpPill(passColors)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UpcomingCard(
    pass: PassSummary,
    leadMinutes: Int,
    tickerState: State<Long>,
    passColors: PassCardColors,
    formats: DisplayFormats,
    hasAlert: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val timing by remember(pass.start, pass.end, leadMinutes) {
        derivedStateOf { PassTiming.at(pass.start, pass.end, Instant.ofEpochMilli(tickerState.value), leadMinutes) }
    }
    val style = passColors.forTiming(timing)
    Card(
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick),
        colors = passCardColorsFor(style),
        border = passCardBorder(style, selected = false, selectedColor = MaterialTheme.colorScheme.primary),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    pass.satName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                if (hasAlert) {
                    Icon(
                        Icons.Filled.Notifications,
                        contentDescription = stringResource(R.string.alert_bell),
                        tint = style.content,
                    )
                }
                PassCountdownPill(pass.start, pass.end, leadMinutes, tickerState, passColors)
            }
            Text(
                stringResource(
                    R.string.overview_pass_line,
                    formats.time(pass.start), formats.oneDecimal(pass.duration.seconds / 60.0),
                    formats.oneDecimal(pass.maxElevationDeg),
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
