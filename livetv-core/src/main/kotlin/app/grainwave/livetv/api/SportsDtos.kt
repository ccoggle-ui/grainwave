// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.api

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** Normalization constants and helpers for the v2 sports API enum values. */
object SportsContract {
    const val UNKNOWN: String = "unknown"

    const val ENRICHMENT_ON: String = "on"
    const val ENRICHMENT_OFF: String = "off"
    const val ENRICHMENT_DEGRADED: String = "degraded"

    const val SPORT_FOOTBALL: String = "football"
    const val SPORT_BASKETBALL: String = "basketball"
    const val SPORT_HOCKEY: String = "hockey"
    const val SPORT_SOCCER: String = "soccer"
    const val SPORT_BASEBALL: String = "baseball"
    const val SPORT_OTHER: String = "other"

    const val KIND_MATCHUP: String = "matchup"
    const val KIND_EVENT: String = "event"

    const val STATE_PRE: String = "pre"
    const val STATE_IN: String = "in"
    const val STATE_POST: String = "post"
    const val STATE_POSTPONED: String = "postponed"
    const val STATE_CANCELED: String = "canceled"
    const val STATE_DELAYED: String = "delayed"
    const val STATE_UNKNOWN: String = UNKNOWN

    const val AVAILABILITY_AVAILABLE: String = "available"
    const val AVAILABILITY_NONE: String = "none"
    const val AVAILABILITY_PENDING: String = "pending"

    const val CHANNEL_SOURCE_TEAMARR: String = "teamarr"
    const val CHANNEL_SOURCE_LINEAR: String = "linear"
    const val CHANNEL_SOURCE_EVENT: String = "event"
    const val CHANNEL_SOURCE_BROADCAST: String = "broadcast"
    const val CHANNEL_SOURCE_TEAM: String = "team"

    const val ENRICHMENT_STATE_OK: String = "ok"
    const val ENRICHMENT_STATE_UNAVAILABLE: String = "unavailable"
    const val ENRICHMENT_STATE_DISABLED: String = "disabled"

    private val ENRICHMENT_STATUSES = setOf(ENRICHMENT_ON, ENRICHMENT_OFF, ENRICHMENT_DEGRADED)
    private val GAME_KINDS = setOf(KIND_MATCHUP, KIND_EVENT)
    private val GAME_STATES = setOf(
        STATE_PRE,
        STATE_IN,
        STATE_POST,
        STATE_POSTPONED,
        STATE_CANCELED,
        STATE_DELAYED,
        STATE_UNKNOWN,
    )
    private val AVAILABILITIES = setOf(AVAILABILITY_AVAILABLE, AVAILABILITY_NONE, AVAILABILITY_PENDING)
    private val CHANNEL_SOURCES = setOf(
        CHANNEL_SOURCE_TEAMARR,
        CHANNEL_SOURCE_LINEAR,
        CHANNEL_SOURCE_EVENT,
        CHANNEL_SOURCE_BROADCAST,
        CHANNEL_SOURCE_TEAM,
    )
    private val ENRICHMENT_BLOCK_STATES = setOf(
        ENRICHMENT_STATE_OK,
        ENRICHMENT_STATE_UNAVAILABLE,
        ENRICHMENT_STATE_DISABLED,
    )

    fun normalizeEnrichmentStatus(raw: String?): String = normalizeEnum(raw, ENRICHMENT_STATUSES)

    fun normalizeGameKind(raw: String?): String = normalizeEnum(raw, GAME_KINDS)

    fun normalizeGameState(raw: String?): String = normalizeEnum(raw, GAME_STATES)

    fun normalizeAvailability(raw: String?): String = normalizeEnum(raw, AVAILABILITIES)

    fun normalizeChannelSource(raw: String?): String = normalizeEnum(raw, CHANNEL_SOURCES)

    fun normalizeEnrichmentBlockState(raw: String?): String = normalizeEnum(raw, ENRICHMENT_BLOCK_STATES)

    private fun normalizeEnum(raw: String?, allowed: Set<String>): String {
        val candidate = raw?.trim()?.lowercase() ?: return UNKNOWN
        return if (candidate in allowed) candidate else UNKNOWN
    }
}

private abstract class NormalizedStringEnumSerializer(
    serialName: String,
    private val normalize: (String?) -> String,
) : KSerializer<String> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor(serialName, PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String {
        val raw = if (decoder is JsonDecoder) {
            val element = decoder.decodeJsonElement()
            if (element is JsonNull || element !is JsonPrimitive) {
                return SportsContract.UNKNOWN
            }
            element.content
        } else {
            decoder.decodeString()
        }
        return normalize(raw)
    }

    override fun serialize(encoder: Encoder, value: String) {
        encoder.encodeString(normalize(value))
    }
}

private object EnrichmentStatusSerializer : NormalizedStringEnumSerializer(
    "app.grainwave.livetv.api.EnrichmentStatus",
    SportsContract::normalizeEnrichmentStatus,
)

private object GameKindSerializer : NormalizedStringEnumSerializer(
    "app.grainwave.livetv.api.GameKind",
    SportsContract::normalizeGameKind,
)

private object GameStateSerializer : NormalizedStringEnumSerializer(
    "app.grainwave.livetv.api.GameState",
    SportsContract::normalizeGameState,
)

private object AvailabilitySerializer : NormalizedStringEnumSerializer(
    "app.grainwave.livetv.api.Availability",
    SportsContract::normalizeAvailability,
)

private object ChannelSourceSerializer : NormalizedStringEnumSerializer(
    "app.grainwave.livetv.api.ChannelSource",
    SportsContract::normalizeChannelSource,
)

private object EnrichmentBlockStateSerializer : NormalizedStringEnumSerializer(
    "app.grainwave.livetv.api.EnrichmentBlockState",
    SportsContract::normalizeEnrichmentBlockState,
)

/** League reference inside [ScheduleSportDto]. */
@Serializable
data class ScheduleLeagueDto(
    val id: String,
    val name: String,
)

/** Sport taxonomy group inside [SportsScheduleResponse]. */
@Serializable
data class ScheduleSportDto(
    val id: String,
    val name: String,
    val leagues: List<ScheduleLeagueDto> = emptyList(),
)

/**
 * Team entry inside [ScheduleGameDto]; [color] and [altColor] are `#RRGGBB`.
 *
 * [logoDark] is drawn for dark backgrounds and may not exist at its address, so fall back to [logo].
 */
@Serializable
data class ScheduleTeamDto(
    val espnId: String? = null,
    val name: String = "",
    val abbr: String = "",
    val logo: String? = null,
    val record: String? = null,
    val score: String? = null,
    val winner: Boolean? = null,
    val color: String? = null,
    val altColor: String? = null,
    val logoLarge: String? = null,
    val logoDark: String? = null,
    val shortName: String? = null,
)

/** Betting line snapshot attached to [ScheduleGameDto] or [OddsBlockDto]. */
@Serializable
data class OddsLineDto(
    val provider: String = "",
    val details: String? = null,
    val overUnder: Double? = null,
    val spread: Double? = null,
    val awayMoneyline: Int? = null,
    val homeMoneyline: Int? = null,
    val asOfUtc: String? = null,
)

/** Single game or event inside [SportsScheduleResponse] and [GameDetailResponse]. */
@Serializable
data class ScheduleGameDto(
    val id: String,
    val aliases: List<String> = emptyList(),
    val sport: String = SportsContract.SPORT_OTHER,
    val league: String,
    val leagueName: String = "",
    @Serializable(with = GameKindSerializer::class)
    val kind: String = SportsContract.UNKNOWN,
    val title: String,
    val away: ScheduleTeamDto? = null,
    val home: ScheduleTeamDto? = null,
    val day: String = "",
    val startUtc: String,
    val endUtc: String? = null,
    @Serializable(with = GameStateSerializer::class)
    val state: String = SportsContract.STATE_UNKNOWN,
    val detail: String? = null,
    val network: String? = null,
    val odds: OddsLineDto? = null,
    val followed: Boolean = false,
    val channelCount: Int = 0,
    val onNow: Boolean = false,
    @Serializable(with = AvailabilitySerializer::class)
    val availability: String = SportsContract.UNKNOWN,
    /** How many of [channelCount] are known to carry the game; 0 from a gateway that does not say. */
    val confirmedChannelCount: Int = 0,
)

/** Sports schedule hub response from `GET /livetv/api/v1/sports/schedule`. */
@Serializable
data class SportsScheduleResponse(
    val v: Int = 2,
    val token: String = "",
    val now: String = "",
    val tz: String = "",
    @Serializable(with = EnrichmentStatusSerializer::class)
    val enrichment: String = SportsContract.UNKNOWN,
    val espnAsOfUtc: String? = null,
    val sports: List<ScheduleSportDto> = emptyList(),
    val games: List<ScheduleGameDto> = emptyList(),
)

/** Live score and status delta for one game inside [SportsLiveResponse]. */
@Serializable
data class LiveGameStateDto(
    val id: String,
    @Serializable(with = GameStateSerializer::class)
    val state: String = SportsContract.STATE_UNKNOWN,
    val detail: String? = null,
    val awayScore: String? = null,
    val homeScore: String? = null,
    val awayWinner: Boolean? = null,
    val homeWinner: Boolean? = null,
)

/** Live scores response from `GET /livetv/api/v1/sports/live`. */
@Serializable
data class SportsLiveResponse(
    val token: String = "",
    val now: String = "",
    val games: List<LiveGameStateDto> = emptyList(),
)

/**
 * Matched channel airing a game inside [GameDetailResponse].
 *
 * [idx] is the final rank when the gateway advertises [GatewayFeatureNames.SPORTS_TEAM_CHANNELS].
 * [confirmed], [label] and [teamId] keep their defaults on a gateway that does not send them.
 */
@Serializable
data class DetailChannelDto(
    val idx: Int,
    val id: String,
    val num: String,
    val name: String,
    @Serializable(with = ChannelSourceSerializer::class)
    val source: String = SportsContract.UNKNOWN,
    val title: String,
    val airStartUtc: String? = null,
    val airEndUtc: String? = null,
    val onNow: Boolean = false,
    val confirmed: Boolean = false,
    val label: String? = null,
    val teamId: String? = null,
)

/** Broadcast market entry inside [GameDetailResponse]. */
@Serializable
data class BroadcastDto(
    val market: String = "",
    val names: List<String> = emptyList(),
)

/**
 * One team of the catalogue, inside [SportsTeamLeagueDto] and [SportsTeamPageResponse].
 *
 * [id] is the ESPN team id, which is also the key `/me/follows` stores. [color] and [altColor] are
 * `#RRGGBB`. [channelCount] is the gateway's own count, so it includes channels hidden on this device.
 */
@Serializable
data class SportsTeamDto(
    val id: String = "",
    val league: String = "",
    val name: String = "",
    val shortName: String = "",
    val abbr: String = "",
    val location: String = "",
    val logo: String? = null,
    val logoLarge: String? = null,
    val logoDark: String? = null,
    val color: String? = null,
    val altColor: String? = null,
    val followed: Boolean = false,
    val channelCount: Int = 0,
)

/** One league and its teams inside [SportsTeamsResponse]. */
@Serializable
data class SportsTeamLeagueDto(
    val id: String = "",
    val name: String = "",
    val teams: List<SportsTeamDto> = emptyList(),
)

/** Team catalogue response from `GET /livetv/api/v1/sports/teams`. */
@Serializable
data class SportsTeamsResponse(
    val leagues: List<SportsTeamLeagueDto> = emptyList(),
)

/** A channel that carries a team, inside [SportsTeamPageResponse]; named like [DetailChannelDto]. */
@Serializable
data class TeamChannelDto(
    val id: String = "",
    val num: String = "",
    val name: String = "",
    val label: String? = null,
    val logo: String? = null,
)

/** One team's page from `GET /livetv/api/v1/sports/teams/{league}/{teamId}`. */
@Serializable
data class SportsTeamPageResponse(
    val team: SportsTeamDto = SportsTeamDto(),
    val channels: List<TeamChannelDto> = emptyList(),
    val games: List<ScheduleGameDto> = emptyList(),
)

/** Venue metadata inside [GameDetailResponse]. */
@Serializable
data class VenueDto(
    val name: String = "",
    val city: String? = null,
)

/** Channel-first game detail response from `GET /livetv/api/v1/sports/games/{id}`. */
@Serializable
data class GameDetailResponse(
    val game: ScheduleGameDto,
    val channels: List<DetailChannelDto> = emptyList(),
    val broadcasts: List<BroadcastDto> = emptyList(),
    val venue: VenueDto? = null,
)

/** Player injury entry inside [InjuryTeamDto]. */
@Serializable
data class InjuryEntryDto(
    val name: String,
    val position: String? = null,
    val status: String = "",
    val type: String? = null,
    val detail: String? = null,
    val returnDate: String? = null,
)

/** Per-team injury list inside [InjuryBlockDto]. */
@Serializable
data class InjuryTeamDto(
    val espnId: String = "",
    val name: String = "",
    val entries: List<InjuryEntryDto> = emptyList(),
)

/** Injury enrichment block inside [GameEnrichmentResponse]. */
@Serializable
data class InjuryBlockDto(
    @Serializable(with = EnrichmentBlockStateSerializer::class)
    val state: String = SportsContract.UNKNOWN,
    val asOfUtc: String? = null,
    val teams: List<InjuryTeamDto> = emptyList(),
)

/** Odds enrichment block inside [GameEnrichmentResponse]. */
@Serializable
data class OddsBlockDto(
    @Serializable(with = EnrichmentBlockStateSerializer::class)
    val state: String = SportsContract.UNKNOWN,
    val line: OddsLineDto? = null,
)

/** Per-game ESPN enrichment response from `GET /livetv/api/v1/sports/games/{id}/enrichment`. */
@Serializable
data class GameEnrichmentResponse(
    val injuries: InjuryBlockDto = InjuryBlockDto(),
    val odds: OddsBlockDto = OddsBlockDto(),
)

/** Per-day game count summary inside [SportsCalendarResponse]. */
@Serializable
data class SportsCalendarDayDto(
    val date: String,
    val games: Int = 0,
    val liveGames: Int = 0,
)

/** Multi-day sports calendar response from `GET /livetv/api/v1/sports/calendar`. */
@Serializable
data class SportsCalendarResponse(
    val from: String,
    val to: String,
    val tz: String = "",
    val days: List<SportsCalendarDayDto> = emptyList(),
)
