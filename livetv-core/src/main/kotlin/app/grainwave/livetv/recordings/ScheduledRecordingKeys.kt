// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.recordings

import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val RECORDING_STATUS_SCHEDULED: String = "scheduled"
private const val RECORDING_STATUS_IN_PROGRESS: String = "in_progress"

/** Lookup key for a scheduled or in-progress recording by [channelId] and parsed UTC [startMs]. */
fun recordingChannelStartKey(channelId: String, startMs: Long): String =
    "start/$channelId@$startMs"

/**
 * Lookup key for a scheduled or in-progress recording by [channelId] and parsed UTC [endMs].
 *
 * Recordings started mid-programme send `nowMs` as `start` and the programme's end as `end`, so
 * matching on `endMs` as well as `startMs` lets in-progress recordings match their guide cell.
 */
fun recordingChannelEndKey(channelId: String, endMs: Long): String =
    "end/$channelId@$endMs"

/**
 * Builds the cheap lookup set of scheduled and in-progress recording keys from [state].
 * Completed, stopped, and failed recordings are excluded.
 */
fun scheduledRecordingKeysOf(state: RecordingsUiState): Set<String> {
    val count = state.scheduled.size + state.inProgress.size
    if (count == 0) return emptySet()
    val keys = HashSet<String>(count * 2)
    addRecordingKeys(keys, state.scheduled)
    addRecordingKeys(keys, state.inProgress)
    return keys
}

/**
 * Builds the cheap lookup set of scheduled and in-progress recording keys from a raw [recordings]
 * list, filtering to `scheduled` and `in_progress` statuses.
 */
fun scheduledRecordingKeysOf(recordings: List<RecordingDto>): Set<String> {
    if (recordings.isEmpty()) return emptySet()
    val keys = HashSet<String>(recordings.size * 2)
    for (recording in recordings) {
        if (recording.status == RECORDING_STATUS_SCHEDULED || recording.status == RECORDING_STATUS_IN_PROGRESS) {
            addRecordingKey(keys, recording)
        }
    }
    return keys
}

/** True when this lookup set contains a scheduled or in-progress recording matching the programme slot. */
fun Set<String>.hasScheduledRecordingFor(
    channelId: String,
    startMs: Long,
    endMs: Long,
): Boolean {
    if (isEmpty()) return false
    return recordingChannelStartKey(channelId, startMs) in this ||
        recordingChannelEndKey(channelId, endMs) in this
}

/** Read-only flow of scheduled and in-progress recording lookup keys derived from [RecordingsViewModel.state]. */
val RecordingsViewModel.scheduledRecordingKeys: Flow<Set<String>>
    get() = state.map(::scheduledRecordingKeysOf).distinctUntilChanged()

private fun addRecordingKeys(target: MutableSet<String>, recordings: List<RecordingDto>) {
    for (recording in recordings) {
        addRecordingKey(target, recording)
    }
}

private fun addRecordingKey(target: MutableSet<String>, recording: RecordingDto) {
    val channelId = recording.channelId.toString()
    parseGuideInstantMs(recording.start)?.let { startMs ->
        target += recordingChannelStartKey(channelId, startMs)
    }
    parseGuideInstantMs(recording.end)?.let { endMs ->
        target += recordingChannelEndKey(channelId, endMs)
    }
}
