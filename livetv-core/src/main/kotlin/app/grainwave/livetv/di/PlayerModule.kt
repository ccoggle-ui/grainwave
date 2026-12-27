// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.di

import android.content.Context
import app.grainwave.audiofx.AudioFxSettings
import app.grainwave.audiofx.audioFxModule
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.hidden.HiddenChannelGate
import app.grainwave.livetv.player.AndroidMultiViewDeviceProbe
import app.grainwave.livetv.player.CompositeLiveStreamSource
import app.grainwave.livetv.player.ExoLivePlayerEngine
import app.grainwave.livetv.player.LivePlayerController
import app.grainwave.livetv.player.LiveStreamSource
import app.grainwave.livetv.player.LiveTvStreamSource
import app.grainwave.livetv.player.LiveTvTimeshiftGateway
import app.grainwave.livetv.player.MultiViewCapability
import app.grainwave.livetv.player.MultiViewDeviceProbe
import app.grainwave.livetv.player.MultiViewPlayerPool
import app.grainwave.livetv.player.MultiViewPlayerPoolFactory
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

/** Qualified so it can never shadow Silo's pooled player client. */
private val LIVETV_STREAM_HTTP_CLIENT = named("livetv_stream_okhttp")

/** The scope the controller launches its issuance and retry jobs on. */
private val LIVETV_PLAYER_SCOPE = named("livetv_player_scope")

/** App-lifetime IO scope for ending HLS timeshift sessions after a screen stops or releases. */
private val LIVETV_TIMESHIFT_CLEANUP_SCOPE = named("livetv_timeshift_cleanup_scope")

/**
 * Koin definitions for the Live TV player.
 *
 * The controller is a `factory`: each player screen (fullscreen, phone PiP, the guide's
 * live preview) owns one, and [LivePlayerController.release] is what frees its
 * ExoPlayer. The scope and the stream client are singletons because they are cheap,
 * reusable and must not be recreated per zap.
 *
 * Every definition here is qualified or type-unique on purpose: `liveTvCoreModule`
 * learned that an unqualified binding loaded after `sharedModules()` silently replaces
 * Silo's own (see the notepad's task 31 note), and Silo already binds `OkHttpClient`
 * and `HttpDataSource.Factory`.
 */
val playerModule: Module = module {
    includes(audioFxModule)

    // A live stream that stops delivering bytes must fail after 10 s of silence into
    // the retry policy rather than hang the channel. The connect budget stays short so
    // a dead gateway cannot delay a zap.
    single<OkHttpClient>(LIVETV_STREAM_HTTP_CLIENT) {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    single(LIVETV_PLAYER_SCOPE) {
        // Issuance and retry failures end the job, not the host app.
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + liveTvScopeFailureHandler("player"))
    }

    single(LIVETV_TIMESHIFT_CLEANUP_SCOPE) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO + liveTvScopeFailureHandler("timeshift-cleanup"))
    }

    single<LiveStreamSource> {
        CompositeLiveStreamSource(
            gateway = LiveTvStreamSource(api = get()),
            lookup = get(),
            credentialVault = get(),
            effectiveSourceResolver = get(),
        )
    }

    factory {
        // Media3 fixes the load control when the player is built, so the start-buffer preset is
        // read here, at player creation: a new preset applies from the next controller on (the
        // screen that owns this one keeps playing). `current` is the preference snapshot, because a
        // Koin factory cannot suspend.
        val preferences: LiveTvPreferences = get()
        LivePlayerController(
            streamSource = get(),
            // Typed `get<OkHttpClient>` on purpose: the definition is registered as an
            // `OkHttpClient`, and Koin resolves by exact type, so an inferred
            // `get<Call.Factory>` would find no definition. `OkHttpClient` is a
            // `Call.Factory`, which is all the engine asks for.
            engine =
                ExoLivePlayerEngine(
                    context = androidContext(),
                    callFactory = get<OkHttpClient>(LIVETV_STREAM_HTTP_CLIENT),
                    startBufferMs = preferences.current.startBufferPreset.bufferForPlaybackMs,
                    audioFxSettings = get(),
                ),
            scope = get(LIVETV_PLAYER_SCOPE),
            profileGate = get(),
            hiddenGate = get(),
            timeshiftGateway =
                LiveTvTimeshiftGateway(
                    api = get(),
                    availabilityHolder = get(),
                    callFactory = get<OkHttpClient>(LIVETV_STREAM_HTTP_CLIENT),
                ),
            cleanupScope = get(LIVETV_TIMESHIFT_CLEANUP_SCOPE),
        )
    }

    // The device probe is the only multi-view definition that touches the Android
    // framework (ActivityManager, MediaCodecList), and it is a `single` because the
    // answers cannot change while the process lives. Nothing is created eagerly.
    single<MultiViewDeviceProbe> { AndroidMultiViewDeviceProbe(androidContext()) }

    single { MultiViewCapability(probe = get()) }

    // A pool's size comes from `MultiViewCapability`, so the graph hands the screen a
    // factory instead of a pool. Everything the pool needs is resolved here, in the
    // definition's own scope: a `get()` inside the returned lambdas would run after this
    // resolution on a scope Koin may already have dropped.
    factory {
        val appContext: Context = androidContext()
        val callFactory: OkHttpClient = get(LIVETV_STREAM_HTTP_CLIENT)
        val preferences: LiveTvPreferences = get()
        val startBufferMs: Int = preferences.current.startBufferPreset.bufferForPlaybackMs
        val streamSource: LiveStreamSource = get()
        val playerScope: CoroutineScope = get(LIVETV_PLAYER_SCOPE)
        val profileGate: LiveTvProfileGate = get()
        val hiddenGate: HiddenChannelGate = get()
        val audioFxSettings: AudioFxSettings = get()
        MultiViewPlayerPoolFactory { maxTiles: Int ->
            MultiViewPlayerPool(
                maxTiles = maxTiles,
                engineFactory = {
                    ExoLivePlayerEngine(
                        context = appContext,
                        callFactory = callFactory,
                        startBufferMs = startBufferMs,
                        audioFxSettings = audioFxSettings,
                    )
                },
                controllerFactory = { engine ->
                    LivePlayerController(
                        streamSource = streamSource,
                        engine = engine,
                        scope = playerScope,
                        profileGate = profileGate,
                        hiddenGate = hiddenGate,
                        timeshiftGateway = null,
                    )
                },
                scope = playerScope,
                hiddenGate = hiddenGate,
            )
        }
    }
}
