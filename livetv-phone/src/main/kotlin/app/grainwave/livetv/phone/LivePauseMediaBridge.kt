// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.player.LivePlayerController
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Immutable notification/lock-screen display metadata for paused live TV. */
internal data class LivePauseMetadata(
    val channelName: String,
    val programmeTitle: String? = null,
)

/**
 * Process-local handle handing [LivePauseMediaSessionService] access to the active
 * [LivePlayerController] and its metadata without holding any View or Context of its own.
 *
 * [onServiceDestroyed] runs when the service ends while this handle is still active, which only the
 * system causes. It belongs to the activity, which must [LivePauseMediaBridge.detach] before it goes.
 */
internal class LivePauseSessionHandle(
    val token: Long,
    val controller: LivePlayerController,
    val metadata: StateFlow<LivePauseMetadata>,
    val onServiceDestroyed: () -> Unit,
    val onPlaybackEnded: () -> Unit = {},
)

/**
 * Process-local registry connecting [LivePlayerPhoneActivity] to [LivePauseMediaSessionService].
 *
 * Each registration receives a monotonic [LivePauseSessionHandle.token] so a dying activity's
 * [detach] cannot clear a newer activity instance's handle. Main thread only.
 */
internal object LivePauseMediaBridge {
    private val nextToken = AtomicLong(1L)
    private val _active = MutableStateFlow<LivePauseSessionHandle?>(null)
    val active: StateFlow<LivePauseSessionHandle?> = _active.asStateFlow()
    private var releaseSession: (() -> Unit)? = null

    fun attach(
        controller: LivePlayerController,
        metadata: StateFlow<LivePauseMetadata>,
        onServiceDestroyed: () -> Unit,
        onPlaybackEnded: () -> Unit = {},
    ): Long {
        val token = nextToken.getAndIncrement()
        _active.value = LivePauseSessionHandle(
            token = token,
            controller = controller,
            metadata = metadata,
            onServiceDestroyed = onServiceDestroyed,
            onPlaybackEnded = onPlaybackEnded,
        )
        return token
    }

    /**
     * Withdraws the handle and releases the media session before returning, so the caller may release
     * the player next. The [active] flow alone would be too late: its collector can be queued.
     */
    fun detach(token: Long) {
        val current = _active.value ?: return
        if (current.token == token) {
            _active.value = null
            releaseSession?.invoke()
        }
    }

    /** Called by the service as it starts; [release] must let go of the player before it returns. */
    fun registerService(release: () -> Unit) {
        releaseSession = release
    }

    /** Called by the service as it is destroyed, with the token of the handle it served last. */
    fun unregisterService(release: () -> Unit, servedToken: Long?) {
        if (releaseSession === release) releaseSession = null
        val current = _active.value ?: return
        if (current.token == servedToken) current.onServiceDestroyed()
    }

    fun clear() {
        _active.value = null
    }
}
