// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.me.g4dpz.HamSatDroid.R
import uk.me.g4dpz.HamSatDroid.data.DefaultProviders
import uk.me.g4dpz.HamSatDroid.data.FileStore
import uk.me.g4dpz.HamSatDroid.data.ProviderStatus
import uk.me.g4dpz.HamSatDroid.data.SettingsRepository
import uk.me.g4dpz.HamSatDroid.data.createAggregatedKepsRepository
import uk.me.g4dpz.HamSatDroid.domain.DiagnosticsSnapshot
import uk.me.g4dpz.HamSatDroid.domain.OrbitalDiagnosticsReport
import uk.me.g4dpz.HamSatDroid.domain.ProviderDiagnostic
import uk.me.g4dpz.HamSatDroid.domain.SatelliteComparison
import java.io.File
import java.io.IOException

private enum class SatelliteFilter { ALL, COMMON, STALE, DISCREPANCIES }

/**
 * Orbital data diagnostics screen (Section 13): provider health/counts, catalogue overlap statistics,
 * searchable per-satellite cross-provider comparison, and manual privacy-safe report sharing.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsScreen(
    settings: SettingsRepository,
    onBack: () -> Unit,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val formats = rememberDisplayFormats()
    val scope = rememberCoroutineScope()

    val appVersion = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
        } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
            "unknown"
        }
    }

    var reloadKey by remember { mutableIntStateOf(0) }
    var snapshot by remember { mutableStateOf<DiagnosticsSnapshot?>(null) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(SatelliteFilter.ALL) }

    LaunchedEffect(reloadKey) {
        snapshot = withContext(ioDispatcher) {
            val repo = createAggregatedKepsRepository(context)
            val configs = DefaultProviders.defaults(amsatEndpoint = settings.amsatGpEndpoint.value)
            OrbitalDiagnosticsReport.build(
                catalogue = repo.loadCatalogue(),
                providerCaches = repo.loadProviderCaches(),
                providerConfigs = configs,
                config = settings.aggregationConfig(),
                nowMillis = System.currentTimeMillis(),
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.diag_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    IconButton(onClick = { reloadKey++ }) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.diag_refresh))
                    }
                    IconButton(
                        enabled = snapshot != null,
                        onClick = {
                            val current = snapshot ?: return@IconButton
                            val subject = resources.getString(R.string.diag_title)
                            val chooserTitle = resources.getString(R.string.diag_share_chooser)
                            scope.launch {
                                val sendIntent = withContext(ioDispatcher) {
                                    try {
                                        val reportText = OrbitalDiagnosticsReport.formatPlainText(current, appVersion)
                                        createDiagnosticShareIntent(context, subject, reportText)
                                    } catch (e: IOException) {
                                        null
                                    }
                                } ?: return@launch
                                try {
                                    context.startActivity(Intent.createChooser(sendIntent, chooserTitle))
                                } catch (e: ActivityNotFoundException) {
                                    // No share target installed on this device.
                                }
                            }
                        },
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = stringResource(R.string.diag_share))
                    }
                },
            )
        },
    ) { padding ->
        val snap = snapshot
        if (snap == null) {
            Column(modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
                Text(stringResource(R.string.passes_loading), style = MaterialTheme.typography.bodyMedium)
            }
            return@Scaffold
        }

        val filteredSatellites = remember(snap.satellites, query, filter) {
            val q = query.trim().lowercase()
            snap.satellites.filter { sat ->
                val matchesFilter = when (filter) {
                    SatelliteFilter.ALL -> true
                    SatelliteFilter.COMMON -> sat.providerNames.size >= 2
                    SatelliteFilter.STALE -> sat.isStale
                    SatelliteFilter.DISCREPANCIES -> sat.hasParameterDiscrepancy
                }
                val matchesQuery = q.isEmpty() ||
                    sat.displayName.lowercase().contains(q) ||
                    sat.catnum.toString().contains(q) ||
                    sat.providerNames.values.any { it.lowercase().contains(q) }
                matchesFilter && matchesQuery
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    stringResource(R.string.diag_section_providers),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            items(snap.providers, key = { "provider_${it.providerId}" }) { provider ->
                ProviderDiagnosticCard(provider, formats)
            }

            item {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Text(
                    stringResource(R.string.diag_section_catalogue),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            item {
                val stats = snap.catalogueStats
                if (stats == null) {
                    Text(stringResource(R.string.diag_no_catalogue), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                stringResource(R.string.diag_catalogue_totals, stats.totalUnique, stats.commonToAllEnabled),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                stringResource(R.string.diag_catalogue_stale, stats.staleCount, stats.discrepancyCount),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (stats.uniqueByProvider.isNotEmpty()) {
                                val uniqueText = stats.uniqueByProvider.entries.joinToString(", ") { (id, c) ->
                                    val label = providerLabelRes(id)?.let { resources.getString(it) } ?: id
                                    "$label: $c"
                                }
                                Text(
                                    stringResource(R.string.diag_catalogue_unique_by, uniqueText),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (stats.selectedByProvider.isNotEmpty()) {
                                val selectedText = stats.selectedByProvider.entries.joinToString(", ") { (id, c) ->
                                    val label = providerLabelRes(id)?.let { resources.getString(it) } ?: id
                                    "$label: $c"
                                }
                                Text(
                                    stringResource(R.string.diag_catalogue_selected_by, selectedText),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }

            if (snap.satellites.isNotEmpty()) {
                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        stringResource(R.string.diag_section_satellites),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            label = { Text(stringResource(R.string.diag_search_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = filter == SatelliteFilter.ALL,
                                onClick = { filter = SatelliteFilter.ALL },
                                label = { Text(stringResource(R.string.diag_filter_all)) },
                            )
                            FilterChip(
                                selected = filter == SatelliteFilter.COMMON,
                                onClick = { filter = SatelliteFilter.COMMON },
                                label = { Text(stringResource(R.string.diag_filter_common)) },
                            )
                            FilterChip(
                                selected = filter == SatelliteFilter.STALE,
                                onClick = { filter = SatelliteFilter.STALE },
                                label = { Text(stringResource(R.string.diag_filter_stale)) },
                            )
                            FilterChip(
                                selected = filter == SatelliteFilter.DISCREPANCIES,
                                onClick = { filter = SatelliteFilter.DISCREPANCIES },
                                label = { Text(stringResource(R.string.diag_filter_discrepancies)) },
                            )
                        }
                    }
                }
                items(filteredSatellites, key = { "sat_${it.catnum}" }) { sat ->
                    SatelliteComparisonCard(sat, formats)
                }
            }
        }
    }
}

@Composable
private fun ProviderDiagnosticCard(provider: ProviderDiagnostic, formats: DisplayFormats) {
    val never = stringResource(R.string.diag_never)
    val label = providerLabelRes(provider.providerId)?.let { stringResource(it) } ?: provider.displayName
    val enabledText = stringResource(if (provider.enabled) R.string.diag_provider_enabled else R.string.diag_provider_disabled)
    val statusText = stringResource(provider.status.labelRes)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(label, style = MaterialTheme.typography.titleSmall)
                Text(
                    "$enabledText · $statusText",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (provider.status == ProviderStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
            Text(provider.endpoint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                stringResource(R.string.diag_provider_counts, provider.validCount, provider.rejectedCount, provider.selectedCount),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(
                    R.string.diag_provider_last_attempt,
                    provider.lastAttemptMillis?.let { formats.dateTime(it) } ?: never,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(
                    R.string.diag_provider_last_success,
                    provider.lastSuccessMillis?.let { formats.dateTime(it) } ?: never,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            provider.lastError?.let { err ->
                Text(
                    stringResource(R.string.diag_provider_error, err),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun SatelliteComparisonCard(sat: SatelliteComparison, formats: DisplayFormats) {
    val selectedProvider = providerLabelRes(sat.selectedProviderId)?.let { stringResource(it) } ?: sat.selectedProviderId
    val reasonLabel = stringResource(sat.selectionReason.labelRes)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(sat.displayName, style = MaterialTheme.typography.titleSmall)
                Text("NORAD ${sat.catnum}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                stringResource(R.string.diag_sat_selected, selectedProvider, reasonLabel),
                style = MaterialTheme.typography.bodySmall,
            )
            for ((pid, pName) in sat.providerNames) {
                val pLabel = providerLabelRes(pid)?.let { stringResource(it) } ?: pid
                val pEpoch = sat.providerEpochs[pid]?.let { formats.dateTime(it) } ?: ""
                Text(
                    stringResource(R.string.diag_sat_provider_row, pLabel, pName, pEpoch),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (sat.providerEpochs.size >= 2) {
                Text(
                    stringResource(R.string.diag_sat_epoch_delta, OrbitalDiagnosticsReport.formatEpochDelta(sat.epochSpreadMillis)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (sat.hasParameterDiscrepancy) {
                Text(
                    stringResource(R.string.diag_flag_discrepancy),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (sat.isStale) {
                Text(
                    stringResource(R.string.diag_flag_stale, sat.ageDays),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (sat.epochRegressionPrevented) {
                Text(
                    stringResource(R.string.diag_flag_regression),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            if (sat.withdrawnSinceMillis != null) {
                Text(
                    stringResource(R.string.diag_flag_withdrawn),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
    }
}

private const val DIAGNOSTICS_CACHE_SUBDIR = "diagnostics"
private const val DIAGNOSTICS_REPORT_FILE = "orbital-diagnostics.txt"

/**
 * Writes [reportText] to the app's cache directory and returns an [Intent.ACTION_SEND] sharing it via [FileProvider]
 * so large reports never hit Android's Binder IPC limit (`TransactionTooLargeException`).
 */
@Throws(IOException::class)
internal fun createDiagnosticShareIntent(context: Context, subject: String, reportText: String): Intent {
    val dir = File(context.cacheDir, DIAGNOSTICS_CACHE_SUBDIR)
    FileStore(dir).writeTextAtomic(DIAGNOSTICS_REPORT_FILE, reportText)
    val reportFile = File(dir, DIAGNOSTICS_REPORT_FILE)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", reportFile)
    return Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(subject, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
