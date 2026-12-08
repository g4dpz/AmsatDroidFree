// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uk.me.g4dpz.HamSatDroid.aim.PointingAxis
import uk.me.g4dpz.HamSatDroid.domain.AggregationStrategy
import uk.me.g4dpz.HamSatDroid.domain.CatnumList
import uk.me.g4dpz.HamSatDroid.domain.PassesMode
import uk.me.g4dpz.HamSatDroid.night.ThemeMode

/** How often automatic background orbital element updates run (FR-033). */
enum class KepsUpdateInterval(val hours: Long, val flexHours: Long) {
    EVERY_6_HOURS(6L, 1L),
    EVERY_12_HOURS(12L, 2L),
    EVERY_24_HOURS(24L, 6L),
    MANUAL(0L, 0L);

    val isAutomatic: Boolean get() = hours > 0L
}

/** The few operations settings need from a key-value store, so they can be tested without Android. */
interface KeyValueStore {
    fun getString(key: String, default: String): String
    fun putString(key: String, value: String)
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getInt(key: String, default: Int): Int
    fun putInt(key: String, value: Int)
}

/**
 * [KeyValueStore] over the app's default shared preferences file (`<package>_preferences`), which is the file the
 * original app used through `PreferenceManager.getDefaultSharedPreferences`. Existing values such as the home
 * location are therefore found where they always were.
 */
class SharedPreferencesStore(private val prefs: SharedPreferences) : KeyValueStore {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)
    )

    // A value stored with a different type (for example by an older version) falls back to the default.
    override fun getString(key: String, default: String): String = try {
        prefs.getString(key, default) ?: default
    } catch (e: ClassCastException) {
        default
    }

    override fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()

    override fun getBoolean(key: String, default: Boolean): Boolean = try {
        prefs.getBoolean(key, default)
    } catch (e: ClassCastException) {
        default
    }

    override fun putBoolean(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()

    override fun getInt(key: String, default: Int): Int = try {
        prefs.getInt(key, default)
    } catch (e: ClassCastException) {
        default
    }

    override fun putInt(key: String, value: Int) = prefs.edit().putInt(key, value).apply()
}

/** A single setting: its current value as a [StateFlow], written through to the store when changed. */
class Setting<T>(initial: T, private val write: (T) -> Unit) {
    private val flow = MutableStateFlow(initial)
    val state: StateFlow<T> get() = flow
    var value: T
        get() = flow.value
        set(v) {
            write(v)
            flow.value = v
        }
}

/**
 * All user settings with their defaults.
 *
 * Values read from the store are checked; anything unknown or out of range (an old or hand-edited preference file)
 * falls back to the default instead of failing. Setters reject invalid values with [IllegalArgumentException].
 *
 * The home location keeps its original keys and string form: `homeLat`, `homeLon` (decimal degrees as text, possibly
 * with a comma from an old locale) and `homeLocator`. Use [LocationText] to read the numbers.
 */
class SettingsRepository(private val store: KeyValueStore) {

    // ---- home location (keys unchanged from earlier versions) ----
    val homeLat = Setting(store.getString(HOME_LAT, DEFAULT_LATLON)) { store.putString(HOME_LAT, it) }
    val homeLon = Setting(store.getString(HOME_LON, DEFAULT_LATLON)) { store.putString(HOME_LON, it) }
    val homeLocator = Setting(store.getString(HOME_LOCATOR, DEFAULT_LOCATOR)) { store.putString(HOME_LOCATOR, it) }

    // ---- keps ----
    val kepsSource = Setting(KepsSource.fromKey(store.getString(KEPS_SOURCE, KepsSource.DEFAULT.key))) {
        store.putString(KEPS_SOURCE, it.key)
    }
    val autoKepsRefresh = Setting(store.getBoolean(AUTO_KEPS_REFRESH, true)) { store.putBoolean(AUTO_KEPS_REFRESH, it) }

    /**
     * Automatic keps update interval (FR-033). Migrates smoothly from the legacy boolean [autoKepsRefresh]:
     * when unset, `autoKepsRefresh == true` maps to [KepsUpdateInterval.EVERY_24_HOURS] and `false` maps to
     * [KepsUpdateInterval.MANUAL].
     */
    val kepsUpdateInterval: Setting<KepsUpdateInterval> = Setting(
        run {
            val raw = store.getString(KEPS_UPDATE_INTERVAL, ABSENT)
            if (raw == ABSENT) {
                if (store.getBoolean(AUTO_KEPS_REFRESH, true)) KepsUpdateInterval.EVERY_24_HOURS
                else KepsUpdateInterval.MANUAL
            } else {
                enumOrDefault(raw, KepsUpdateInterval.EVERY_24_HOURS)
            }
        }
    ) { interval ->
        store.putString(KEPS_UPDATE_INTERVAL, interval.name)
        // Keep legacy boolean in sync for any code still checking autoKepsRefresh
        if (autoKepsRefresh.value != interval.isAutomatic) {
            autoKepsRefresh.value = interval.isAutomatic
        }
    }

    /** Enabled orbital element providers (at least one provider must always remain enabled — Section 12.1). */
    val enabledProviders: Setting<List<String>> = Setting(
        parseProviderList(store.getString(ENABLED_PROVIDERS, ABSENT), DEFAULT_PROVIDERS)
    ) { list ->
        val cleaned = list.filter { it in KNOWN_PROVIDERS }.distinct()
        require(cleaned.isNotEmpty()) { "At least one orbital data provider must remain enabled" }
        store.putString(ENABLED_PROVIDERS, cleaned.joinToString(","))
    }

    /** Ordered provider priority used for Strategy B and for tie-breaking Strategy A. */
    val providerPriority: Setting<List<String>> = Setting(
        normalizePriority(parseProviderList(store.getString(PROVIDER_PRIORITY, ABSENT), DEFAULT_PROVIDERS))
    ) { list ->
        val normalized = normalizePriority(list)
        store.putString(PROVIDER_PRIORITY, normalized.joinToString(","))
    }

    /** Multi-source aggregation strategy (Section 12.2). */
    val aggregationStrategy: Setting<AggregationStrategy> = Setting(
        enumOrDefault(store.getString(AGGREGATION_STRATEGY, AggregationStrategy.NEWEST_EPOCH.name), AggregationStrategy.NEWEST_EPOCH)
    ) { store.putString(AGGREGATION_STRATEGY, it.name) }

    /** Configurable AMSAT JSON GP endpoint (accommodating migration from the beta server — Section 3.1). */
    val amsatGpEndpoint: Setting<String> = Setting(
        store.getString(AMSAT_GP_ENDPOINT, DefaultProviders.DEFAULT_AMSAT_GP_URL)
            .trim()
            .takeIf { it.startsWith("https://") }
            ?: DefaultProviders.DEFAULT_AMSAT_GP_URL
    ) { url ->
        val trimmed = url.trim()
        require(trimmed.startsWith("https://")) { "AMSAT GP endpoint must use https:// ($url)" }
        store.putString(AMSAT_GP_ENDPOINT, trimmed)
    }

    /** Current multi-provider aggregation configuration snapshot. */
    fun aggregationConfig(): AggregationConfig = AggregationConfig(
        enabledProviderIds = enabledProviders.value,
        providerPriority = providerPriority.value,
        strategy = aggregationStrategy.value,
    )

    // ---- pass calculation ----
    /** Whether the passes screen calculates for one satellite or all the user's chosen satellites together. */
    val passesMode = Setting(enumOrDefault(store.getString(PASSES_MODE, PassesMode.ONE.name), PassesMode.ONE)) {
        store.putString(PASSES_MODE, it.name)
    }

    /** How far ahead to look for passes: 0 means "next pass only", otherwise 6, 12 or 24 hours. */
    val calcHoursAhead = Setting(store.getInt(CALC_HOURS_AHEAD, 0).takeIf { it in CALC_HOURS_CHOICES } ?: 0) {
        require(it in CALC_HOURS_CHOICES) { "Hours ahead must be one of $CALC_HOURS_CHOICES: $it" }
        store.putInt(CALC_HOURS_AHEAD, it)
    }

    // ---- selection (used by the app and the widget) ----
    /** Catalogue number of the satellite last selected, or 0 if none. */
    val selectedCatnum = Setting(store.getInt(SELECTED_CATNUM, 0).coerceAtLeast(0)) { store.putInt(SELECTED_CATNUM, it) }

    // ---- alerts ----
    val alertLeadMinutes = Setting(
        store.getInt(ALERT_LEAD_MINUTES, DEFAULT_ALERT_LEAD_MINUTES).takeIf { it in ALERT_LEAD_CHOICES }
            ?: DEFAULT_ALERT_LEAD_MINUTES
    ) {
        require(it in ALERT_LEAD_CHOICES) { "Alert lead time must be one of $ALERT_LEAD_CHOICES: $it" }
        store.putInt(ALERT_LEAD_MINUTES, it)
    }
    val spokenAlerts = Setting(store.getBoolean(SPOKEN_ALERTS, false)) { store.putBoolean(SPOKEN_ALERTS, it) }

    /** Whether the one-time "allow exact alarms?" offer has been shown, so it is not shown again. */
    val askedExactAlarm = Setting(store.getBoolean(ASKED_EXACT_ALARM, false)) { store.putBoolean(ASKED_EXACT_ALARM, it) }

    // ---- first-run setup ----
    /**
     * Whether the setup guide has been finished or skipped, so it does not open by itself again. False on a fresh
     * install and on an upgrade (the key is new); see `SetupPolicy` for when the guide opens.
     */
    val setupFinished = Setting(store.getBoolean(SETUP_FINISHED, false)) { store.putBoolean(SETUP_FINISHED, it) }

    // ---- sky view ----
    val compassEnabled = Setting(store.getBoolean(COMPASS_ENABLED, false)) { store.putBoolean(COMPASS_ENABLED, it) }
    val pointingAxis = Setting(enumOrDefault(store.getString(POINTING_AXIS, PointingAxis.TOP_EDGE.name), PointingAxis.TOP_EDGE)) {
        store.putString(POINTING_AXIS, it.name)
    }
    val keepScreenOn = Setting(store.getBoolean(KEEP_SCREEN_ON, true)) { store.putBoolean(KEEP_SCREEN_ON, it) }

    // ---- appearance ----
    val themeMode = Setting(enumOrDefault(store.getString(THEME_MODE, ThemeMode.SYSTEM.name), ThemeMode.SYSTEM)) {
        store.putString(THEME_MODE, it.name)
    }
    val autoRedNight = Setting(store.getBoolean(AUTO_RED_NIGHT, false)) { store.putBoolean(AUTO_RED_NIGHT, it) }

    /** Whether the world map is centred on the home longitude (the picture wraps round) instead of longitude 0. */
    val centreMapOnHome = Setting(store.getBoolean(CENTRE_MAP_ON_HOME, false)) { store.putBoolean(CENTRE_MAP_ON_HOME, it) }


    // ---- overview ----
    val overviewHours = Setting(
        store.getInt(OVERVIEW_HOURS, DEFAULT_OVERVIEW_HOURS).takeIf { it in OVERVIEW_HOUR_CHOICES } ?: DEFAULT_OVERVIEW_HOURS
    ) {
        require(it in OVERVIEW_HOUR_CHOICES) { "Overview hours must be one of $OVERVIEW_HOUR_CHOICES: $it" }
        store.putInt(OVERVIEW_HOURS, it)
    }
    val overviewMinElevation = Setting(
        store.getInt(OVERVIEW_MIN_ELEVATION, 0).takeIf { it in OVERVIEW_MIN_ELEVATION_CHOICES } ?: 0
    ) {
        require(it in OVERVIEW_MIN_ELEVATION_CHOICES) {
            "Minimum elevation must be one of $OVERVIEW_MIN_ELEVATION_CHOICES: $it"
        }
        store.putInt(OVERVIEW_MIN_ELEVATION, it)
    }

    // ---- contact planner ----
    /** The other stations saved for the contact planner, at most [SavedStation.MAX_STATIONS]. */
    val plannerStations = Setting(SavedStationsJson.read(store.getString(PLANNER_STATIONS, ""))) {
        require(it.size <= SavedStation.MAX_STATIONS) { "At most ${SavedStation.MAX_STATIONS} stations can be saved: ${it.size}" }
        store.putString(PLANNER_STATIONS, SavedStationsJson.write(it))
    }

    /** The id of the station the planner uses, or empty when none is chosen. It may name a station that was deleted. */
    val plannerStationId = Setting(store.getString(PLANNER_STATION_ID, "")) { store.putString(PLANNER_STATION_ID, it) }

    /** The lowest elevation either station can use; one value for both stations (open decision P4). */
    val plannerMinElevation = Setting(
        store.getInt(PLANNER_MIN_ELEVATION, 0).takeIf { it in PLANNER_MIN_ELEVATION_CHOICES } ?: 0
    ) {
        require(it in PLANNER_MIN_ELEVATION_CHOICES) {
            "Planner minimum elevation must be one of $PLANNER_MIN_ELEVATION_CHOICES: $it"
        }
        store.putInt(PLANNER_MIN_ELEVATION, it)
    }

    val plannerHours = Setting(
        store.getInt(PLANNER_HOURS, DEFAULT_PLANNER_HOURS).takeIf { it in PLANNER_HOUR_CHOICES } ?: DEFAULT_PLANNER_HOURS
    ) {
        require(it in PLANNER_HOUR_CHOICES) { "Planner hours must be one of $PLANNER_HOUR_CHOICES: $it" }
        store.putInt(PLANNER_HOURS, it)
    }

    /** Whether the planner searches every satellite in the keps source, not just the selected one. */
    val plannerAllSatellites = Setting(store.getBoolean(PLANNER_ALL_SATELLITES, false)) {
        store.putBoolean(PLANNER_ALL_SATELLITES, it)
    }

    // ---- chosen satellites ----
    /**
     * The satellites the user has chosen to be offered. While the key is absent (nothing chosen yet) this reads as the
     * ISS and nothing is written; once saved, the stored value is read back exactly, even when empty.
     */
    val mySatellites = Setting(
        if (store.getString(MY_SATELLITES, ABSENT) == ABSENT) setOf(CatnumList.ISS)
        else CatnumList.parse(store.getString(MY_SATELLITES, ""))
    ) {
        store.putString(MY_SATELLITES, CatnumList.format(it))
        mySatellitesChosen.value = true
    }
    /**
     * Whether the user has ever saved a list (pressed Done in the chooser), even an empty one. Read from the store, set
     * by saving [mySatellites]; do not set it directly. Once true it stays true.
     */
    val mySatellitesChosen = Setting(store.getString(MY_SATELLITES, ABSENT) != ABSENT) { }
    /** Whether the user pressed "Not now" on the choose-your-satellites banner on the passes screen. */
    val choosePromptDismissed = Setting(store.getBoolean(CHOOSE_PROMPT_DISMISSED, false)) {
        store.putBoolean(CHOOSE_PROMPT_DISMISSED, it)
    }

    private inline fun <reified E : Enum<E>> enumOrDefault(name: String, default: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: default

    private fun parseProviderList(raw: String, fallback: List<String>): List<String> {
        if (raw == ABSENT) return fallback
        val parsed = raw.split(',').map { it.trim() }.filter { it in KNOWN_PROVIDERS }.distinct()
        return parsed.ifEmpty { fallback }
    }

    private fun normalizePriority(list: List<String>): List<String> {
        val valid = list.filter { it in KNOWN_PROVIDERS }.distinct()
        return valid + DEFAULT_PROVIDERS.filterNot { it in valid }
    }

    companion object {
        const val HOME_LAT = "homeLat"
        const val HOME_LON = "homeLon"
        const val HOME_LOCATOR = "homeLocator"
        const val DEFAULT_LATLON = "0"
        const val DEFAULT_LOCATOR = "JJ00aa"

        const val KEPS_SOURCE = "kepsSource"
        const val AUTO_KEPS_REFRESH = "autoKepsRefresh"
        const val KEPS_UPDATE_INTERVAL = "kepsUpdateInterval"
        const val ENABLED_PROVIDERS = "kepsEnabledProviders"
        const val PROVIDER_PRIORITY = "kepsProviderPriority"
        const val AGGREGATION_STRATEGY = "kepsAggregationStrategy"
        const val AMSAT_GP_ENDPOINT = "kepsAmsatGpEndpoint"
        val DEFAULT_PROVIDERS = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP)
        val KNOWN_PROVIDERS = DEFAULT_PROVIDERS.toSet()
        const val SELECTED_CATNUM = "selectedCatnum"
        const val PASSES_MODE = "passesMode"
        const val CALC_HOURS_AHEAD = "calcHoursAhead"
        const val ALERT_LEAD_MINUTES = "alertLeadMinutes"
        const val SPOKEN_ALERTS = "spokenAlerts"
        const val ASKED_EXACT_ALARM = "askedExactAlarm"
        const val SETUP_FINISHED = "setupFinished"
        const val COMPASS_ENABLED = "compassEnabled"
        const val POINTING_AXIS = "pointingAxis"
        const val KEEP_SCREEN_ON = "keepScreenOn"
        const val THEME_MODE = "themeMode"
        const val AUTO_RED_NIGHT = "autoRedNight"
        const val CENTRE_MAP_ON_HOME = "centreMapOnHome"
        const val OVERVIEW_HOURS = "overviewHours"
        const val OVERVIEW_MIN_ELEVATION = "overviewMinElevation"
        const val PLANNER_STATIONS = "plannerStations"
        const val PLANNER_STATION_ID = "plannerStationId"
        const val PLANNER_MIN_ELEVATION = "plannerMinElevation"
        const val PLANNER_HOURS = "plannerHours"
        const val PLANNER_ALL_SATELLITES = "plannerAllSatellites"
        const val MY_SATELLITES = "mySatellites"
        const val CHOOSE_PROMPT_DISMISSED = "choosePromptDismissed"
        // A value no saved list can equal (a saved list holds digits and commas only).
        private const val ABSENT = "\u0000absent"

        const val DEFAULT_ALERT_LEAD_MINUTES = 5
        val ALERT_LEAD_CHOICES = listOf(5, 10, 15, 30)
        val CALC_HOURS_CHOICES = listOf(0, 6, 12, 24)
        const val DEFAULT_OVERVIEW_HOURS = 12
        val OVERVIEW_HOUR_CHOICES = listOf(6, 12, 24)
        val OVERVIEW_MIN_ELEVATION_CHOICES = listOf(0, 10, 20, 30)
        val PLANNER_MIN_ELEVATION_CHOICES = listOf(0, 5, 10, 15, 20, 30)
        const val DEFAULT_PLANNER_HOURS = 24
        val PLANNER_HOUR_CHOICES = listOf(12, 24, 48)
    }
}

/**
 * Reads the home location text stored in settings. Earlier versions could store a comma as the decimal separator on
 * some devices, so a comma is accepted; values are always parsed independently of the device locale.
 */
object LocationText {
    /** The number, or null if the text is not a valid number. */
    fun toDegrees(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

    /** Locale-independent text for storing [degrees]. */
    fun fromDegrees(degrees: Double): String = degrees.toString()
}
