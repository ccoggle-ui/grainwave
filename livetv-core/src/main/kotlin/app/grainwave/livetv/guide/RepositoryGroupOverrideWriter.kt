// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide

import android.database.SQLException
import app.grainwave.livetv.repository.GroupOverrideRepository
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Stores overrides for [scope]. A write finishes even when the screen closes right after it starts. */
class RepositoryGroupOverrideWriter(
    private val repository: GroupOverrideRepository,
    private val scope: String,
) : GroupOverrideWriter {
    override suspend fun setOrder(orderedGroupIds: List<Int>) = write { repository.setOrder(scope, orderedGroupIds) }

    override suspend fun rename(groupId: Int, name: String?) = write { repository.rename(scope, groupId, name) }

    override suspend fun resetAll() = write { repository.resetAll(scope) }

    private suspend fun write(block: suspend () -> Unit): Boolean =
        try {
            withContext(NonCancellable) { block() }
            true
        } catch (_: SQLException) {
            false
        }
}
