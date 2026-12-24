// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import androidx.media3.common.Player
import app.grainwave.livetv.hidden.HiddenChannelGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * What one multi-view tile currently is.
 *
 * The same vocabulary as [LiveState], flattened so a grid renders one value per slot,
 * plus [NotEnoughDecoders], which no controller state can express: the device refused a
 * decoder for that tile only. It is a state, not a string: the UI owns the wording.
 */
sealed interface MultiViewTileState {
    /** Nothing is tuned on this tile (a fresh pool, a removed tile). */
    data object Idle : MultiViewTileState

    /** A signed URL is being requested and prepared. */
    data class Tuning(
        val channel: LiveChannel,
    ) : MultiViewTileState

    /** The tile is playing. */
    data class Playing(
        val channel: LiveChannel,
    ) : MultiViewTileState

    /** The tile is waiting out a retry; its neighbours do not pause for it. */
    data class Retrying(
        val channel: LiveChannel,
        val attempt: Int,
        val maxAttempts: Int,
    ) : MultiViewTileState

    /** The tile stopped on [kind] and stays stopped until it is re-tuned. */
    data class Failed(
        val channel: LiveChannel?,
        val kind: LiveErrorKind,
    ) : MultiViewTileState

    /**
     * The device had no video decoder left for this tile, so the tile was released while
     * the others kept playing. The viewer picks another channel (or drops the tile).
     */
    data object NotEnoughDecoders : MultiViewTileState
}

/** Maps a controller state onto the tile vocabulary; pure, so it is tested on the JVM. */
internal fun multiViewTileState(state: LiveState): MultiViewTileState =
    when (state) {
        LiveState.Idle -> MultiViewTileState.Idle
        is LiveState.Tuning -> MultiViewTileState.Tuning(state.channel)
        is LiveState.Playing -> MultiViewTileState.Playing(state.channel)
        is LiveState.Retrying -> MultiViewTileState.Retrying(state.channel, state.attempt, state.maxAttempts)
        is LiveState.Error ->
            if (state.kind == LiveErrorKind.ChannelHidden) {
                MultiViewTileState.Idle
            } else {
                MultiViewTileState.Failed(state.channel, state.kind)
            }
    }

/**
 * The players of one multi-view screen: up to [maxTiles] live tiles, exactly one of them
 * with audio.
 *
 * Ownership and lifecycle:
 * - The pool builds every tile up front — one controller and one engine each, all idle —
 *   so a tile switch never pays for player construction. Nothing is prepared, and no
 *   decoder is allocated, until [tune]; the N idle players cost a few MB together.
 * - [tune] hands the tile's channel to its own [LivePlayerController], so every tile
 *   keeps the gateway issuance, retry budget and perf markers of the fullscreen player.
 *   There is no second player stack here: [controllerFactory] builds the same controller
 *   the fullscreen screen uses, over the same [LivePlayerEngine] abstraction.
 * - Only the focused tile has audio and no resolution cap ([LiveTrackProfile]); every
 *   other tile is muted and capped at 1280x720. [focus] re-selects tracks on the players
 *   and never re-tunes, so moving the D-pad costs no stream and no re-buffer.
 * - A tile whose player cannot get a video decoder becomes
 *   [MultiViewTileState.NotEnoughDecoders] and its controller is released; the other
 *   tiles are untouched, because the failure is a device resource, not a stream fault.
 * - [leave] releases every tile but the focused one and returns that controller for the
 *   fullscreen player to adopt, with audio and full quality restored — the way out of
 *   multi-view that keeps the channel playing.
 * - Each tile's controller enforces the restricted-profile gate itself, so a tile that is
 *   refused or stopped by it becomes [MultiViewTileState.Failed], and a controller handed
 *   back by [leave] stays covered.
 *
 * All methods are main-thread calls, as Media3 requires, and [scope] is the main scope
 * the state mirroring and the deferred releases run on.
 */
class MultiViewPlayerPool(
    /** Slots this pool manages; [MultiViewLimits.maxTiles] decides the number. */
    val maxTiles: Int,
    private val engineFactory: () -> LivePlayerEngine,
    private val controllerFactory: (LivePlayerEngine) -> LivePlayerController,
    private val scope: CoroutineScope,
    private val hiddenGate: HiddenChannelGate? = null,
) {
    init {
        require(maxTiles >= 1) { "a multi-view pool needs at least one tile, got $maxTiles" }
    }

    private val _focusedIndex: MutableStateFlow<Int> = MutableStateFlow(0)

    /** Index of the tile that has audio and owns the accent border. */
    val focusedIndex: StateFlow<Int> = _focusedIndex.asStateFlow()

    private var closed: Boolean = false

    private val tiles: List<Tile> = List(maxTiles) { index -> Tile(index).also { it.start() } }

    /** Slots in this pool; the grid renders one cell per slot. */
    val tileCount: Int
        get() = tiles.size

    /** Every tile's state in slot order, for a grid that renders all cells at once. */
    val tileStates: Flow<List<MultiViewTileState>> =
        combine(tiles.map { it.state }) { states -> states.toList() }

    /** The state of one tile. */
    fun state(index: Int): StateFlow<MultiViewTileState> = tiles[index].state.asStateFlow()

    /** The tile's Media3 player for a `PlayerView`/`PlayerSurface`, or null once retired. */
    fun player(index: Int): Player? = tiles[index].player

    /** Tunes [channel] on tile [index], building the tile again if it was retired. */
    fun tune(
        index: Int,
        channel: LiveChannel,
    ) {
        // A pool that has been left or released ignores a late tune, like a released
        // controller does: a screen tearing down must not crash on a race.
        if (closed) return
        val tile = tiles[index]
        val gate = hiddenGate
        if (gate == null) {
            startAndTuneTile(tile, channel)
            return
        }
        tile.cancelPendingGate()
        tile.gateJob =
            scope.launch {
                val allowed = gate.allows(channel)
                if (closed) return@launch
                if (!allowed) {
                    if (!tile.retired) {
                        tile.controller?.stop()
                        tile.state.value = MultiViewTileState.Idle
                    }
                    return@launch
                }
                startAndTuneTile(tile, channel)
            }
    }

    private fun startAndTuneTile(
        tile: Tile,
        channel: LiveChannel,
    ) {
        if (tile.retired) tile.start()
        LivePerf.mark("multiview_tile_tune slot=${tile.index}", channel.id)
        tile.controller?.tune(channel)
    }

    /** Tunes tile [index] to [channelId] without a display name. */
    fun tune(
        index: Int,
        channelId: Int,
    ) {
        tune(index, LiveChannel(channelId))
    }

    /**
     * Moves focus — and with it audio and the resolution cap — to tile [index] without
     * re-tuning any tile.
     */
    fun focus(index: Int) {
        require(index in tiles.indices) { "no tile $index; this pool has ${tiles.size}" }
        val target = tiles[index]
        // Don't move audio focus onto a retired or empty slot, which would mute every live tile.
        if (target.retired || target.controller == null) return
        _focusedIndex.value = index
        tiles.forEach { tile ->
            // A retired tile has no player to configure; tune() applies the profile when
            // it rebuilds one.
            if (!tile.retired) tile.engine?.setTrackProfile(profileFor(tile.index))
        }
    }

    /** Releases tile [index] and leaves its slot empty; the focus stays where it was. */
    fun remove(index: Int) {
        require(index in tiles.indices) { "no tile $index; this pool has ${tiles.size}" }
        tiles[index].retire()
    }

    /**
     * Leaves multi-view: releases every tile but [focusedIndex] and hands that tile's
     * controller back with audio and full quality restored, so the caller can re-attach
     * it to the fullscreen player without a gap.
     *
     * Returns null when the caller names a tile that was already retired (out of
     * decoders, or removed): then there is nothing to keep playing.
     */
    fun leave(focusedIndex: Int = _focusedIndex.value): LivePlayerController? {
        require(focusedIndex in tiles.indices) { "no tile $focusedIndex; this pool has ${tiles.size}" }
        val survivor = tiles[focusedIndex]
        closed = true
        tiles.forEach { tile -> if (tile !== survivor) tile.retire() }
        _focusedIndex.value = focusedIndex
        val controller = survivor.controller
        if (controller == null) return null
        survivor.engine?.setTrackProfile(LiveTrackProfile.FULLSCREEN)
        survivor.handOff()
        return controller
    }

    /** Releases every tile, the focused one included. The pool is unusable afterwards. */
    fun release() {
        closed = true
        tiles.forEach { it.retire() }
    }

    private fun profileFor(index: Int): LiveTrackProfile =
        if (index == _focusedIndex.value) LiveTrackProfile.FULLSCREEN else LiveTrackProfile.MULTI_VIEW_TILE

    /**
     * A tile's player reported that the device had no decoder for it: show that on this
     * tile only and give its decoders back.
     */
    private fun onDecoderFailure(index: Int) {
        val tile = tiles[index]
        if (closed || tile.retired) return
        val failedChannelId = when (val current = tile.state.value) {
            is MultiViewTileState.Tuning -> current.channel.id
            is MultiViewTileState.Playing -> current.channel.id
            is MultiViewTileState.Retrying -> current.channel.id
            is MultiViewTileState.Failed -> current.channel?.id
            MultiViewTileState.Idle, MultiViewTileState.NotEnoughDecoders -> null
        }
        LivePerf.mark("multiview_tile_decoder_error slot=$index", failedChannelId)
        // Retired first, so the release below (which makes the controller emit Idle)
        // cannot overwrite the state this tile has to keep showing.
        tile.retired = true
        tile.state.value = MultiViewTileState.NotEnoughDecoders
        // Off the player callback: releasing an ExoPlayer from inside its own error
        // listener is not safe. The detached controller is released even if the viewer
        // has re-tuned this slot in the meantime.
        val failed = tile.detachPlayer()
        scope.launch { failed?.release() }
    }

    /** One slot: the engine and controller it owns, and the state mirrored from the controller. */
    private inner class Tile(
        val index: Int,
    ) {
        val state: MutableStateFlow<MultiViewTileState> = MutableStateFlow(MultiViewTileState.Idle)

        var engine: LivePlayerEngine? = null
            private set

        var controller: LivePlayerController? = null
            private set

        private var mirror: Job? = null

        var gateJob: Job? = null

        fun cancelPendingGate() {
            gateJob?.cancel()
            gateJob = null
        }

        /**
         * True once the tile gave its player up — removed, released, handed back through
         * [leave], or out of decoders. A retired tile has no player and accepts a [start].
         */
        var retired: Boolean = false

        val player: Player?
            get() = if (retired) null else controller?.player

        /** Builds this tile's engine and controller and starts mirroring its state. */
        fun start() {
            val newEngine = engineFactory()
            newEngine.setTrackProfile(profileFor(index))
            newEngine.setDecoderFailureListener { onDecoderFailure(index) }
            val newController = controllerFactory(newEngine)
            engine = newEngine
            controller = newController
            retired = false
            state.value = MultiViewTileState.Idle
            mirror =
                scope.launch {
                    newController.state.collect { live ->
                        if (!retired) {
                            val previous = state.value
                            val next = multiViewTileState(live)
                            state.value = next
                            when (live) {
                                is LiveState.Playing -> if (previous !is MultiViewTileState.Playing) {
                                    LivePerf.mark("multiview_tile_first_frame slot=$index", live.channel.id)
                                }
                                is LiveState.Error -> LivePerf.mark(
                                    "multiview_tile_error slot=$index kind=${live.kind::class.simpleName}",
                                    live.channel?.id,
                                )
                                else -> Unit
                            }
                        }
                    }
                }
        }

        /** Releases the player and leaves the slot empty. */
        fun retire() {
            cancelPendingGate()
            retired = true
            detachPlayer()?.release()
            state.value = MultiViewTileState.Idle
        }

        /**
         * Stops mirroring and gives the player up, returning the controller the caller must
         * release — outside a player callback when it came from one. Null when the tile had
         * no player left.
         */
        fun detachPlayer(): LivePlayerController? {
            mirror?.cancel()
            mirror = null
            engine?.setDecoderFailureListener(null)
            val detached = controller
            controller = null
            engine = null
            return detached
        }

        /** Stops mirroring and detaches pool callbacks: the caller owns the controller from here. */
        fun handOff() {
            cancelPendingGate()
            mirror?.cancel()
            mirror = null
            engine?.setDecoderFailureListener(null)
            retired = true
            controller = null
            engine = null
        }
    }
}

/**
 * Creates a multi-view pool for one screen.
 *
 * The pool's size comes from [MultiViewCapability], so the Koin graph cannot build one on
 * its own; a screen asks for this factory, evaluates the capability and creates the pool.
 */
fun interface MultiViewPlayerPoolFactory {
    fun create(maxTiles: Int): MultiViewPlayerPool
}
