// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.discovery

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import app.grainwave.livetv.guide.custom.GuideCustomization
import app.grainwave.livetv.guide.custom.decodeGuideCustomization
import app.grainwave.livetv.guide.custom.encodeGuideCustomization
import app.grainwave.livetv.player.LiveAspectMode
import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.recordings.RECORDING_PAD_END_MINUTES_DEFAULT
import app.grainwave.livetv.recordings.RECORDING_PAD_START_MINUTES_DEFAULT
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.recordings.clampRecordingPaddingMinutes
import app.grainwave.livetv.reminders.REMINDER_LEAD_MINUTES_DEFAULT
import app.grainwave.livetv.reminders.normalizeReminderLeadMinutes
import app.grainwave.livetv.remote.RemoteAction
import app.grainwave.livetv.remote.RemoteButton
import app.grainwave.livetv.remote.decodeRemoteShortcuts
import app.grainwave.livetv.remote.encodeRemoteShortcuts
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/**
 * Four-tile multi-view layout choice on TV.
 *
 * Persisted by [wireValue] in `livetv_prefs` (`multi_view_four_tile_layout`), so renaming or
 * reordering entries never invalidates an existing choice. [GRID_2X2] is the default.
 */
enum class MultiViewFourTileLayout(
    val wireValue: String,
) {
    /** Four equal tiles in a 2x2 grid. */
    GRID_2X2("grid_2x2"),

    /** One large main tile (~2/3 width) on the left with three small tiles stacked on the right. */
    ONE_LARGE_THREE_SMALL("one_large_three_small"),
    ;

    /** The other four-tile layout. */
    fun toggled(): MultiViewFourTileLayout =
        when (this) {
            GRID_2X2 -> ONE_LARGE_THREE_SMALL
            ONE_LARGE_THREE_SMALL -> GRID_2X2
        }

    companion object {
        /** The layout in force when the viewer has not chosen one. */
        val DEFAULT: MultiViewFourTileLayout = GRID_2X2

        /** The layout [raw] names, or [DEFAULT] when the stored value is absent or unknown. */
        fun fromWire(raw: String?): MultiViewFourTileLayout {
            val value = raw?.trim()?.lowercase() ?: return DEFAULT
            return entries.firstOrNull { it.wireValue == value } ?: DEFAULT
        }
    }
}

/**
 * Persisted Live TV preferences: gateway discovery, the playback start buffer, whether sports
 * scores are hidden, how long before a programme a reminder fires, which source is active, and
 * whether the first-run source notice has been shown. Never stores credentials or tokens.
 */
data class LiveTvGatewayPrefs(
    val discoveredGatewayUrl: String? = null,
    val manualOverrideUrl: String? = null,
    val preferLan: Boolean = true,
    val startBufferPreset: LiveStartBufferPreset = LiveStartBufferPreset.DEFAULT,
    val liveAspectMode: LiveAspectMode = LiveAspectMode.DEFAULT,
    val hideSportsScores: Boolean = true,
    val reminderLeadMinutes: Int = REMINDER_LEAD_MINUTES_DEFAULT,
    val activeSourceId: String = "gateway",
    val hasSeenSourceNotice: Boolean = false,
    val matchFrameRate: Boolean = false,
    val multiViewFourTileLayout: MultiViewFourTileLayout = MultiViewFourTileLayout.DEFAULT,
    val remoteShortcuts: Map<RemoteButton, RemoteAction> = emptyMap(),
    val guideCustomization: GuideCustomization = GuideCustomization.DEFAULT,
    val recordingPadStartMinutes: Int = RECORDING_PAD_START_MINUTES_DEFAULT,
    val recordingPadEndMinutes: Int = RECORDING_PAD_END_MINUTES_DEFAULT,
) {
    /** Per-device recording start/end padding bundled for request builders and settings UI. */
    val recordingPadding: RecordingPadding
        get() = RecordingPadding(
            startMinutes = recordingPadStartMinutes,
            endMinutes = recordingPadEndMinutes,
        )
}

/**
 * DataStore-backed persistence for the Live TV preferences above.
 *
 * [current] exists because the live player has to know the start-buffer preset while it builds its
 * ExoPlayer, where it cannot suspend: Media3 fixes `bufferForPlaybackMs` at build time and a Koin
 * factory cannot await a flow. The snapshot is refreshed by whoever collects [state], which the
 * discovery layer does at every app start.
 */
class LiveTvPreferences(
    private val dataStore: DataStore<Preferences>,
) {
    /** The preferences most recently emitted on [state]; the defaults until someone collects it. */
    @Volatile
    private var snapshot: LiveTvGatewayPrefs = LiveTvGatewayPrefs()

    /** False until [state] has emitted once, so [snapshot] still holds the defaults. */
    @Volatile
    private var snapshotLoaded: Boolean = false

    /** The preferences in force without suspending; see the class note on how fresh this is. */
    val current: LiveTvGatewayPrefs
        get() = snapshot

    /**
     * The active source id from the latest [state] emission, or null while [snapshot] still holds
     * the defaults because nobody has collected [state] yet. The guide's source routing reads this
     * so a cold open whose discovery pass already loaded the preferences does not wait on a fresh
     * DataStore collection before it can start the first catalog query; the live flow follows, so a
     * snapshot that a later emission supersedes is corrected as soon as that emission lands.
     */
    val currentActiveSourceIdIfLoaded: String?
        get() = if (snapshotLoaded) snapshot.activeSourceId else null

    /** Emits persisted gateway, playback, sports, reminder and source preference updates. */
    val state: Flow<LiveTvGatewayPrefs> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { prefs ->
            LiveTvGatewayPrefs(
                discoveredGatewayUrl = prefs[KEY_DISCOVERED_GATEWAY_URL]?.takeIf { it.isNotBlank() },
                manualOverrideUrl = prefs[KEY_MANUAL_OVERRIDE_URL]?.takeIf { it.isNotBlank() },
                preferLan = prefs[KEY_PREFER_LAN] ?: true,
                startBufferPreset = LiveStartBufferPreset.fromWire(prefs[KEY_START_BUFFER_PRESET]),
                liveAspectMode = LiveAspectMode.fromWire(prefs[KEY_LIVE_ASPECT_MODE]),
                hideSportsScores = prefs[KEY_HIDE_SPORTS_SCORES] ?: true,
                reminderLeadMinutes = normalizeReminderLeadMinutes(
                    prefs[KEY_REMINDER_LEAD_MINUTES] ?: REMINDER_LEAD_MINUTES_DEFAULT,
                ),
                activeSourceId = prefs[KEY_ACTIVE_SOURCE_ID]?.takeIf { it.isNotBlank() } ?: "gateway",
                hasSeenSourceNotice = prefs[KEY_HAS_SEEN_SOURCE_NOTICE] ?: false,
                matchFrameRate = prefs[KEY_MATCH_FRAME_RATE] ?: false,
                multiViewFourTileLayout = MultiViewFourTileLayout.fromWire(prefs[KEY_MULTI_VIEW_FOUR_TILE_LAYOUT]),
                remoteShortcuts = decodeRemoteShortcuts(prefs[KEY_REMOTE_SHORTCUTS]),
                guideCustomization = decodeGuideCustomization(prefs[KEY_GUIDE_CUSTOMIZATION]),
                recordingPadStartMinutes = clampRecordingPaddingMinutes(
                    prefs[KEY_RECORDING_PAD_START_MINUTES] ?: RECORDING_PAD_START_MINUTES_DEFAULT,
                ),
                recordingPadEndMinutes = clampRecordingPaddingMinutes(
                    prefs[KEY_RECORDING_PAD_END_MINUTES] ?: RECORDING_PAD_END_MINUTES_DEFAULT,
                ),
            )
        }
        .onEach {
            snapshot = it
            snapshotLoaded = true
        }

    /** The picture aspect/scaling mode used by the fullscreen live player. */
    val liveAspectMode: Flow<LiveAspectMode> = state.map { it.liveAspectMode }.distinctUntilChanged()

    /** Whether sports scores stay hidden across Live TV; the sports screens follow this. */
    val hideSportsScores: Flow<Boolean> = state.map { it.hideSportsScores }.distinctUntilChanged()

    /** The id of the guide source currently shown; `"gateway"` until a local source is picked. */
    val activeSourceId: Flow<String> = state.map { it.activeSourceId }.distinctUntilChanged()

    /** Whether the first-run direct-source notice has already been shown. */
    val hasSeenSourceNotice: Flow<Boolean> = state.map { it.hasSeenSourceNotice }.distinctUntilChanged()

    /** Whether TV live playback matches the display's refresh rate to the channel's frame rate (Pro). */
    val matchFrameRate: Flow<Boolean> = state.map { it.matchFrameRate }.distinctUntilChanged()

    /** The four-tile multi-view layout on TV (`2x2` grid or `1 large + 3 small`). */
    val multiViewFourTileLayout: Flow<MultiViewFourTileLayout> =
        state.map { it.multiViewFourTileLayout }.distinctUntilChanged()

    /** Device-local TV remote button shortcut assignments (Pro). */
    val remoteShortcuts: Flow<Map<RemoteButton, RemoteAction>> =
        state.map { it.remoteShortcuts }.distinctUntilChanged()

    /** Device-local EPG guide customization settings (Pro). */
    val guideCustomization: Flow<GuideCustomization> =
        state.map { it.guideCustomization }.distinctUntilChanged()

    /** Per-device recording start/end padding in minutes, clamped to `0..60`. */
    val recordingPadding: Flow<RecordingPadding> =
        state.map { it.recordingPadding }.distinctUntilChanged()

    /** Persists the last resolved gateway base URL. */
    suspend fun setDiscoveredGatewayUrl(url: String?) {
        val normalized = normalizeUrl(url)
        dataStore.edit { prefs ->
            if (normalized == null) {
                prefs.remove(KEY_DISCOVERED_GATEWAY_URL)
            } else {
                prefs[KEY_DISCOVERED_GATEWAY_URL] = normalized
            }
        }
    }

    /** Persists or clears the user-configured manual gateway URL override. */
    suspend fun setManualOverrideUrl(url: String?) {
        val normalized = normalizeUrl(url)
        dataStore.edit { prefs ->
            if (normalized == null) {
                prefs.remove(KEY_MANUAL_OVERRIDE_URL)
            } else {
                prefs[KEY_MANUAL_OVERRIDE_URL] = normalized
            }
        }
    }

    /** Persists whether discovery should prefer `/info.lanBaseUrl` when reachable. */
    suspend fun setPreferLan(preferLan: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_PREFER_LAN] = preferLan
        }
    }

    /** Persists the start-buffer preset the next player is built with. */
    suspend fun setStartBufferPreset(preset: LiveStartBufferPreset) {
        dataStore.edit { prefs ->
            prefs[KEY_START_BUFFER_PRESET] = preset.wireValue
        }
    }

    /** Persists the fullscreen live player's picture aspect/scaling mode. */
    suspend fun setLiveAspectMode(mode: LiveAspectMode) {
        dataStore.edit { prefs ->
            prefs[KEY_LIVE_ASPECT_MODE] = mode.wireValue
        }
    }

    /** Persists whether sports scores are hidden. */
    suspend fun setHideSportsScores(hide: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_HIDE_SPORTS_SCORES] = hide
        }
    }

    /**
     * Persists the reminder lead time in minutes.
     *
     * Only 1, 2 and 5 are offered; anything else snaps to the nearest of them (see
     * [normalizeReminderLeadMinutes]) so a stale or hand-edited value still schedules a reminder.
     */
    suspend fun setReminderLeadMinutes(minutes: Int) {
        dataStore.edit { prefs ->
            prefs[KEY_REMINDER_LEAD_MINUTES] = normalizeReminderLeadMinutes(minutes)
        }
    }

    /** Persists which guide source is active; a blank id clears back to the gateway default. */
    suspend fun setActiveSourceId(activeSourceId: String) {
        val normalized = activeSourceId.trim().takeIf { it.isNotEmpty() }
        dataStore.edit { prefs ->
            if (normalized == null) {
                prefs.remove(KEY_ACTIVE_SOURCE_ID)
            } else {
                prefs[KEY_ACTIVE_SOURCE_ID] = normalized
            }
        }
    }

    /** Persists whether the first-run direct-source notice has been shown. */
    suspend fun setHasSeenSourceNotice(hasSeen: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_HAS_SEEN_SOURCE_NOTICE] = hasSeen
        }
    }

    /** Persists whether TV live playback switches the display refresh rate to match the channel. */
    suspend fun setMatchFrameRate(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_MATCH_FRAME_RATE] = enabled
        }
    }

    /** Persists the four-tile multi-view layout choice. */
    suspend fun setMultiViewFourTileLayout(layout: MultiViewFourTileLayout) {
        dataStore.edit { prefs ->
            prefs[KEY_MULTI_VIEW_FOUR_TILE_LAYOUT] = layout.wireValue
        }
    }

    /** Persists the action assigned to [button]; [RemoteAction.DEFAULT] clears that button's override. */
    suspend fun setRemoteShortcut(button: RemoteButton, action: RemoteAction) {
        dataStore.edit { prefs ->
            val updated = LinkedHashMap(decodeRemoteShortcuts(prefs[KEY_REMOTE_SHORTCUTS]))
            if (action == RemoteAction.DEFAULT) {
                updated.remove(button)
            } else {
                updated[button] = action
            }
            val encoded = encodeRemoteShortcuts(updated)
            if (encoded.isEmpty()) {
                prefs.remove(KEY_REMOTE_SHORTCUTS)
            } else {
                prefs[KEY_REMOTE_SHORTCUTS] = encoded
            }
        }
    }

    /** Persists the full device-local remote shortcut assignment map. */
    suspend fun setRemoteShortcuts(assignments: Map<RemoteButton, RemoteAction>) {
        val encoded = encodeRemoteShortcuts(assignments)
        dataStore.edit { prefs ->
            if (encoded.isEmpty()) {
                prefs.remove(KEY_REMOTE_SHORTCUTS)
            } else {
                prefs[KEY_REMOTE_SHORTCUTS] = encoded
            }
        }
    }

    /** Persists device-local EPG guide customization; [GuideCustomization.DEFAULT] clears the key. */
    suspend fun setGuideCustomization(customization: GuideCustomization) {
        dataStore.edit { prefs ->
            if (customization.isDefault) {
                prefs.remove(KEY_GUIDE_CUSTOMIZATION)
            } else {
                prefs[KEY_GUIDE_CUSTOMIZATION] = encodeGuideCustomization(customization)
            }
        }
    }

    /** Persists how many minutes early new recordings start, clamped to `0..60`. */
    suspend fun setRecordingPadStartMinutes(minutes: Int) {
        dataStore.edit { prefs ->
            prefs[KEY_RECORDING_PAD_START_MINUTES] = clampRecordingPaddingMinutes(minutes)
        }
    }

    /** Persists how many minutes late new recordings end, clamped to `0..60`. */
    suspend fun setRecordingPadEndMinutes(minutes: Int) {
        dataStore.edit { prefs ->
            prefs[KEY_RECORDING_PAD_END_MINUTES] = clampRecordingPaddingMinutes(minutes)
        }
    }

    companion object {
        const val DATA_STORE_NAME: String = "livetv_prefs"

        private val KEY_DISCOVERED_GATEWAY_URL = stringPreferencesKey("discovered_gateway_url")
        private val KEY_MANUAL_OVERRIDE_URL = stringPreferencesKey("manual_override_url")
        private val KEY_PREFER_LAN = booleanPreferencesKey("prefer_lan")
        private val KEY_START_BUFFER_PRESET = stringPreferencesKey("start_buffer_preset")
        private val KEY_LIVE_ASPECT_MODE = stringPreferencesKey("live_aspect_mode")
        private val KEY_HIDE_SPORTS_SCORES = booleanPreferencesKey("hide_sports_scores")
        private val KEY_REMINDER_LEAD_MINUTES = intPreferencesKey("reminder_lead_minutes")
        private val KEY_ACTIVE_SOURCE_ID = stringPreferencesKey("active_source_id")
        private val KEY_HAS_SEEN_SOURCE_NOTICE = booleanPreferencesKey("has_seen_source_notice")
        private val KEY_MATCH_FRAME_RATE = booleanPreferencesKey("match_frame_rate")
        private val KEY_MULTI_VIEW_FOUR_TILE_LAYOUT = stringPreferencesKey("multi_view_four_tile_layout")
        private val KEY_REMOTE_SHORTCUTS = stringPreferencesKey("remote_shortcuts")
        private val KEY_GUIDE_CUSTOMIZATION = stringPreferencesKey("guide_customization")
        private val KEY_RECORDING_PAD_START_MINUTES = intPreferencesKey("recording_pad_start_minutes")
        private val KEY_RECORDING_PAD_END_MINUTES = intPreferencesKey("recording_pad_end_minutes")

        /** Creates the singleton `livetv_prefs` DataStore in [context]. */
        fun createDataStore(context: Context): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                produceFile = { context.applicationContext.preferencesDataStoreFile(DATA_STORE_NAME) },
            )

        private fun normalizeUrl(raw: String?): String? =
            raw?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
    }
}
