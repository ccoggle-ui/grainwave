// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.reminders

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.api.RemindersResponse

/** Outcome of one `/me/reminders` call, decoupled from Ktor so the service is unit testable. */
sealed interface ReminderSourceResult {
    /** The gateway answered with the caller's full reminder list. */
    data class Success(
        val reminders: List<Reminder>,
        val etag: String? = null,
    ) : ReminderSourceResult

    /** `304 Not Modified`: the caller's set is unchanged since the etag it sent. */
    data object NotModified : ReminderSourceResult

    /** The gateway rejected the call, or could not be reached. */
    data class Failure(
        val code: String,
        val detail: String = "",
    ) : ReminderSourceResult {
        companion object {
            const val NETWORK_ERROR: String = "network_error"
        }
    }
}

/**
 * Reads and mutates the caller's synced reminders on the gateway.
 *
 * Every mutation returns the caller's full reminder list, so a caller can replace its mirror with
 * the answer instead of re-reading `/me/reminders` afterwards.
 */
interface ReminderSource {
    /** `GET /api/v1/me/reminders`. */
    suspend fun fetch(ifNoneMatch: String? = null): ReminderSourceResult

    /** `POST /api/v1/me/reminders`: create or update one reminder. */
    suspend fun create(reminder: Reminder, ifMatch: String? = null): ReminderSourceResult

    /** `DELETE /api/v1/me/reminders?kind=&refId=`. */
    suspend fun remove(
        kind: ReminderKind,
        refId: String,
        ifMatch: String? = null,
    ): ReminderSourceResult
}

/** [ReminderSource] over the todo 31 gateway client ([LiveTvApi]'s reminders methods). */
class GatewayReminderSource(
    private val api: LiveTvApi,
) : ReminderSource {
    override suspend fun fetch(ifNoneMatch: String?): ReminderSourceResult =
        api.getReminders(ifNoneMatch = ifNoneMatch).toSourceResult()

    override suspend fun create(
        reminder: Reminder,
        ifMatch: String?,
    ): ReminderSourceResult = api.addReminder(reminder.toRequest(), ifMatch = ifMatch).toSourceResult()

    override suspend fun remove(
        kind: ReminderKind,
        refId: String,
        ifMatch: String?,
    ): ReminderSourceResult =
        api.deleteReminder(kind = kind.wireValue, refId = refId, ifMatch = ifMatch).toSourceResult()

    private fun GatewayResult<RemindersResponse>.toSourceResult(): ReminderSourceResult =
        when (val result = this) {
            is GatewayResult.Success -> ReminderSourceResult.Success(
                reminders = result.data.reminders.mapNotNull { it.toReminder() },
                etag = result.etag,
            )

            GatewayResult.NotModified -> ReminderSourceResult.NotModified

            is GatewayResult.Problem -> ReminderSourceResult.Failure(
                code = result.code,
                detail = result.detail.ifBlank { result.title },
            )

            is GatewayResult.NetworkError -> ReminderSourceResult.Failure(
                code = ReminderSourceResult.Failure.NETWORK_ERROR,
                detail = result.cause.message.orEmpty(),
            )
        }
}
