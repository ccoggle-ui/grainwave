// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.api

import kotlinx.serialization.Serializable

/** RFC 9457 / 7807 problem response emitted by the Live TV gateway. */
@Serializable
data class GatewayProblemDto(
    val type: String = "",
    val title: String = "",
    val status: Int = 0,
    val detail: String = "",
    val code: String = "",
)

/** Well-known problem codes returned by the Live TV gateway. */
object GatewayProblemCodes {
    const val AUTHENTICATION_REQUIRED: String = "authentication_required"
    const val INVALID_CREDENTIAL: String = "invalid_credential"
    const val IMPERSONATION_NOT_ALLOWED: String = "impersonation_not_allowed"
    const val SILO_UNAVAILABLE: String = "silo_unavailable"
    const val LIVETV_NOT_ENABLED: String = "livetv_not_enabled"
    const val ADMIN_REQUIRED: String = "admin_required"
    const val RATE_LIMITED: String = "rate_limited"
    const val PERMISSION_DENIED: String = "permission_denied"
    const val INVALID_REQUEST: String = "invalid_request"
    const val CATALOG_UNAVAILABLE: String = "catalog_unavailable"
    const val GUIDE_UNAVAILABLE: String = "guide_unavailable"
    const val BACKEND_UNAVAILABLE: String = "backend_unavailable"
    const val PRECONDITION_FAILED: String = "precondition_failed"
    const val NOT_FOUND: String = "not_found"
    const val SPORTS_NOT_READY: String = "sports_not_ready"
    const val GAME_NOT_FOUND: String = "game_not_found"
    const val RECORDING_LIMIT_REACHED: String = "recording_limit_reached"
    const val RECORDING_CONFLICT: String = "recording_conflict"
    const val RECORDING_NOT_ACTIVE: String = "recording_not_active"
}

/** Well-known feature names advertised by the Live TV gateway in `/api/v1/info` and `/api/v1/me`. */
object GatewayFeatureNames {
    const val SPORTS: String = "sports"
    const val SPORTS_TEAM_CHANNELS: String = "sports.teamChannels"
    const val SPORTS_TEAMS: String = "sports.teams"
    const val CHANNELS_GROUP_LAYOUT: String = "channels.groupLayout"
    const val LIVE_PAUSE: String = "live.pause"
    const val STREAM_HLS: String = "stream_hls"
    const val DVR_PADDING: String = "dvr.padding"
    const val DVR_STOP: String = "dvr.stop"
}

/** Rejection body returned by the stream relay on 429 or 503. */
@Serializable
data class StreamRelayErrorDto(
    val reason: String = "",
)

/** Response from `GET /livetv/healthz`. */
@Serializable
data class HealthDto(
    val status: String,
    val guideParseErrors: Int = 0,
)

/** Public gateway metadata from `GET /livetv/api/v1/info`. */
@Serializable
data class GatewayInfoDto(
    val version: String,
    val features: List<String> = emptyList(),
    val sourceUrl: String = "",
    val lanBaseUrl: String? = null,
    val streamBaseUrl: String = "",
    val livePauseSeconds: Int? = null,
)

/** Caller capability summary from `GET /livetv/api/v1/me`. */
@Serializable
data class MeDto(
    val enabled: Boolean,
    val backendId: String,
    val streamLimit: Int,
    val features: List<String> = emptyList(),
    val livePauseSeconds: Int? = null,
)

/** Channel group entry inside [ChannelsResponse]. */
@Serializable
data class ChannelGroupDto(
    val id: Int,
    val name: String,
    val order: Int,
    /** True for a group reached from Sports and not from the guide; an older gateway sends nothing. */
    val sportsOnly: Boolean = false,
)

/** Channel entry inside [ChannelsResponse] and [SearchResponse]. */
@Serializable
data class ChannelDto(
    val id: Int,
    val number: Double? = null,
    val name: String,
    val tvgId: String? = null,
    val groupId: Int,
    val logoUrl: String? = null,
)

/** Channel catalog response from `GET /livetv/api/v1/channels`. */
@Serializable
data class ChannelsResponse(
    val etag: String,
    val groups: List<ChannelGroupDto> = emptyList(),
    val channels: List<ChannelDto> = emptyList(),
    val stale: Boolean = false,
)

/** Programme entry inside [GuideResponse], [NowResponse], and [SearchResponse]. */
@Serializable
data class GuideProgrammeDto(
    val id: String,
    val start: String,
    val end: String,
    val title: String,
    val subTitle: String? = null,
    val desc: String? = null,
    val category: List<String> = emptyList(),
    val isLive: Boolean = false,
    val isNew: Boolean = false,
    val isPremiere: Boolean = false,
    val isRepeat: Boolean = false,
    val imageUrl: String? = null,
)

/** Windowed EPG response from `GET /livetv/api/v1/guide`. */
@Serializable
data class GuideResponse(
    val programmes: Map<String, List<GuideProgrammeDto>> = emptyMap(),
    val stale: Boolean = false,
)

/** Current and next programme pair for a channel in [NowResponse]. */
@Serializable
data class NowChannelDto(
    val current: GuideProgrammeDto? = null,
    val next: GuideProgrammeDto? = null,
)

/** Current and next programmes response from `GET /livetv/api/v1/now`. */
@Serializable
data class NowResponse(
    val asOf: String,
    val channels: Map<String, NowChannelDto> = emptyMap(),
    val stale: Boolean = false,
)

/** Programme match entry inside [SearchResponse]. */
@Serializable
data class SearchProgrammeHitDto(
    val channelId: Int,
    val programme: GuideProgrammeDto,
)

/** Channel and programme search response from `GET /livetv/api/v1/search`. */
@Serializable
data class SearchResponse(
    val channels: List<ChannelDto> = emptyList(),
    val programmes: List<SearchProgrammeHitDto> = emptyList(),
    val stale: Boolean = false,
)

/** Signed stream URL response from `POST /livetv/api/v1/streams/{channelId}`. */
@Serializable
data class StreamIssuanceDto(
    val url: String,
    val expiresAt: String,
    /** The version of the channel the URL carries: `source`, or a transcoded variant such as `p720_60`. */
    val variant: String = "source",
)

/** Optional request body for `POST /livetv/api/v1/streams/{channelId}?format=hls` handing over an active `.ts` slot. */
@Serializable
data class StreamHandoverRequest(
    val replaces: String,
) {
    override fun toString(): String = "StreamHandoverRequest(replaces=***)"
}

/** Request body for `PUT /livetv/api/v1/me/favorites` and `PUT /livetv/api/v1/me/channel-order`. */
@Serializable
data class SyncChannelIdsRequest(
    val channelIds: List<String>,
)

/** Response from `GET` or `PUT /livetv/api/v1/me/favorites`. */
@Serializable
data class FavoritesResponse(
    val etag: String,
    val channelIds: List<String> = emptyList(),
)

/** Response from `GET` or `PUT /livetv/api/v1/me/channel-order`. */
@Serializable
data class ChannelOrderResponse(
    val etag: String,
    val channelIds: List<String> = emptyList(),
)

/** Request body for `POST /livetv/api/v1/me/follows`. */
@Serializable
data class FollowRequest(
    val teamKey: String,
    val league: String,
)

/** Followed team entry inside [FollowsResponse]. */
@Serializable
data class UserFollowDto(
    val teamKey: String,
    val league: String,
)

/** Response from `GET`, `POST`, or `DELETE /livetv/api/v1/me/follows`. */
@Serializable
data class FollowsResponse(
    val etag: String,
    val follows: List<UserFollowDto> = emptyList(),
)

/** Request body for `POST /livetv/api/v1/me/reminders`. */
@Serializable
data class ReminderRequest(
    val kind: String,
    val refId: String,
    val channelId: String,
    val startUtc: String,
    val title: String,
)

/** Request body for `DELETE /livetv/api/v1/me/reminders`. */
@Serializable
data class DeleteReminderRequest(
    val kind: String,
    val refId: String,
)

/** Synced reminder entry inside [RemindersResponse]. */
@Serializable
data class UserReminderDto(
    val kind: String,
    val refId: String,
    val channelId: String,
    val startUtc: String,
    val title: String,
)

/** Response from `GET`, `POST`, or `DELETE /livetv/api/v1/me/reminders`. */
@Serializable
data class RemindersResponse(
    val etag: String,
    val reminders: List<UserReminderDto> = emptyList(),
)

/** Request body for `POST /livetv/api/v1/recordings`. */
@Serializable
data class CreateRecordingRequest(
    val channelId: Int,
    val programmeId: String? = null,
    val start: String? = null,
    val end: String? = null,
    val title: String? = null,
    val padStartMinutes: Int? = null,
    val padEndMinutes: Int? = null,
)

/** Recording metadata returned by the DVR endpoints. */
@Serializable
data class RecordingDto(
    val id: String,
    val channelId: Int,
    val channelName: String? = null,
    val start: String,
    val end: String,
    val status: String,
    val title: String? = null,
    val subTitle: String? = null,
    val description: String? = null,
    val playable: Boolean,
    val recordStart: String? = null,
    val recordEnd: String? = null,
    val notice: String? = null,
)

/** Response from `GET /livetv/api/v1/recordings`. */
@Serializable
data class RecordingsListResponse(
    val recordings: List<RecordingDto> = emptyList(),
)

/** Signed playback token response from `POST /livetv/api/v1/recordings/{id}/play`. */
@Serializable
data class RecordingPlayResponse(
    val url: String,
    val token: String,
    val kind: String,
    val expiresAt: String,
)
