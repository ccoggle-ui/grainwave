// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

/**
 * Debug-only switches for finding why a device's video freezes while audio plays.
 *
 * Read once per engine from `<external files dir>/live_diag.txt` (one `key=value` per
 * line), and only when the app itself is debuggable, so a release build never reads it.
 * Keys: `exclude` (comma-separated decoder names to skip), `nonidr` (`0` removes
 * `FLAG_ALLOW_NON_IDR_KEYFRAMES`), `log` (`1` logs decoder counters every 2 s as `LiveDiag`).
 */
internal data class LiveDiagConfig(
    val excludedDecoders: Set<String> = emptySet(),
    val allowNonIdrKeyframes: Boolean = true,
    val logCounters: Boolean = false,
) {
    companion object {
        const val FILE_NAME: String = "live_diag.txt"

        fun load(context: Context): LiveDiagConfig {
            val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            if (!debuggable) return LiveDiagConfig()
            val file = context.getExternalFilesDir(null)?.let { File(it, FILE_NAME) } ?: return LiveDiagConfig()
            if (!file.isFile) return LiveDiagConfig()
            val values =
                runCatching { file.readLines() }
                    .getOrDefault(emptyList())
                    .mapNotNull { line ->
                        val index = line.indexOf('=')
                        if (index <= 0) null else line.substring(0, index).trim() to line.substring(index + 1).trim()
                    }.toMap()
            return LiveDiagConfig(
                excludedDecoders =
                    values["exclude"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
                allowNonIdrKeyframes = values["nonidr"] != "0",
                logCounters = values["log"] == "1",
            ).also { Log.i(TAG, "diag config $it") }
        }

        private const val TAG: String = "LiveDiag"
    }
}

/** Logs the decoder counters every [INTERVAL_MS] while [start]ed; one instance per player. */
internal class LiveDecoderCounterLogger(
    private val player: ExoPlayer,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false

    private val tick =
        object : Runnable {
            override fun run() {
                if (!running) return
                val video = player.videoDecoderCounters
                val audio = player.audioDecoderCounters
                Log.i(
                    TAG,
                    "state=${player.playbackState} playing=${player.isPlaying} pos=${player.currentPosition} " +
                        "video[${describe(video)}] audio[rendered=${audio?.renderedOutputBufferCount}] " +
                        "format=${player.videoFormat?.let { "${it.width}x${it.height}@${it.frameRate}" }}",
                )
                handler.postDelayed(this, INTERVAL_MS)
            }
        }

    fun start() {
        if (running) return
        running = true
        handler.postDelayed(tick, INTERVAL_MS)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
    }

    private fun describe(counters: DecoderCounters?): String {
        if (counters == null) return "none"
        counters.ensureUpdated()
        return "queued=${counters.queuedInputBufferCount} rendered=${counters.renderedOutputBufferCount} " +
            "skipped=${counters.skippedOutputBufferCount} dropped=${counters.droppedBufferCount} " +
            "droppedToKeyframe=${counters.droppedToKeyframeCount} maxConsecDropped=${counters.maxConsecutiveDroppedBufferCount}"
    }

    private companion object {
        const val TAG: String = "LiveDiag"
        const val INTERVAL_MS: Long = 2_000L
    }
}
