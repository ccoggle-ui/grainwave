// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import android.app.Activity
import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Process
import android.util.Log
import android.util.Rational
import androidx.annotation.RequiresApi
import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.zap.PipActionMapper

private const val PIP_LOG_TAG: String = "LiveTvPhonePip"
private const val REQUEST_CODE_CHANNEL_UP: Int = 1001
private const val REQUEST_CODE_CHANNEL_DOWN: Int = 1002
private const val REQUEST_CODE_CLOSE: Int = 1003
private const val REQUEST_CODE_PLAY_PAUSE: Int = 1004
private const val REQUEST_CODE_GO_LIVE: Int = 1005
private const val DEFAULT_MAX_PIP_ACTIONS: Int = 3

internal const val ACTION_PIP_PLAY_PAUSE: String = "app.grainwave.livetv.phone.PIP_PLAY_PAUSE"
internal const val ACTION_PIP_GO_LIVE: String = "app.grainwave.livetv.phone.PIP_GO_LIVE"

/** Coarse timeshift state that changes the set of PiP RemoteActions. */
internal enum class PhonePipTimeshiftMode {
    UNAVAILABLE,
    LIVE,
    SWITCHING_PAUSED,
    SWITCHING_RESUMING,
    PAUSED,
    BEHIND_LIVE,
}

internal enum class PhonePipActionKind {
    CHANNEL_UP,
    CHANNEL_DOWN,
    PLAY,
    PAUSE,
    GO_TO_LIVE,
    CLOSE,
}

internal fun LiveTimeshift.toPipMode(): PhonePipTimeshiftMode = when (this) {
    LiveTimeshift.Unavailable,
    is LiveTimeshift.Lost,
    -> PhonePipTimeshiftMode.UNAVAILABLE
    LiveTimeshift.Live -> PhonePipTimeshiftMode.LIVE
    is LiveTimeshift.Switching ->
        if (resumeRequested) PhonePipTimeshiftMode.SWITCHING_RESUMING else PhonePipTimeshiftMode.SWITCHING_PAUSED
    is LiveTimeshift.Paused -> PhonePipTimeshiftMode.PAUSED
    is LiveTimeshift.BehindLive -> PhonePipTimeshiftMode.BEHIND_LIVE
}

/**
 * Resolves the PiP action buttons for the current playback mode:
 * - Recording: Close only.
 * - Live TV with timeshift unavailable/lost: Channel up, Channel down, Close.
 * - Live TV while live/switching: adds Play/Pause when the device allows at least 4 PiP actions,
 *   keeping Channel up, Channel down, and Close.
 * - Live TV while Paused or BehindLive: replaces Channel up/down with Play/Pause and Go to live,
 *   keeping Close (3 actions, fitting every Android PiP device).
 */
internal fun resolvePhonePipActions(
    isRecording: Boolean,
    timeshiftMode: PhonePipTimeshiftMode,
    maxActions: Int,
): List<PhonePipActionKind> {
    if (isRecording) return listOf(PhonePipActionKind.CLOSE)
    return when (timeshiftMode) {
        PhonePipTimeshiftMode.UNAVAILABLE -> listOf(
            PhonePipActionKind.CHANNEL_UP,
            PhonePipActionKind.CHANNEL_DOWN,
            PhonePipActionKind.CLOSE,
        )
        PhonePipTimeshiftMode.LIVE -> if (maxActions >= 4) {
            listOf(
                PhonePipActionKind.CHANNEL_UP,
                PhonePipActionKind.CHANNEL_DOWN,
                PhonePipActionKind.PAUSE,
                PhonePipActionKind.CLOSE,
            )
        } else {
            listOf(
                PhonePipActionKind.CHANNEL_UP,
                PhonePipActionKind.CHANNEL_DOWN,
                PhonePipActionKind.CLOSE,
            )
        }
        PhonePipTimeshiftMode.SWITCHING_PAUSED -> if (maxActions >= 4) {
            listOf(
                PhonePipActionKind.CHANNEL_UP,
                PhonePipActionKind.CHANNEL_DOWN,
                PhonePipActionKind.PLAY,
                PhonePipActionKind.CLOSE,
            )
        } else {
            listOf(
                PhonePipActionKind.CHANNEL_UP,
                PhonePipActionKind.CHANNEL_DOWN,
                PhonePipActionKind.CLOSE,
            )
        }
        PhonePipTimeshiftMode.SWITCHING_RESUMING -> if (maxActions >= 4) {
            listOf(
                PhonePipActionKind.CHANNEL_UP,
                PhonePipActionKind.CHANNEL_DOWN,
                PhonePipActionKind.PAUSE,
                PhonePipActionKind.CLOSE,
            )
        } else {
            listOf(
                PhonePipActionKind.CHANNEL_UP,
                PhonePipActionKind.CHANNEL_DOWN,
                PhonePipActionKind.CLOSE,
            )
        }
        PhonePipTimeshiftMode.PAUSED -> listOf(
            PhonePipActionKind.PLAY,
            PhonePipActionKind.GO_TO_LIVE,
            PhonePipActionKind.CLOSE,
        )
        PhonePipTimeshiftMode.BEHIND_LIVE -> listOf(
            PhonePipActionKind.PAUSE,
            PhonePipActionKind.GO_TO_LIVE,
            PhonePipActionKind.CLOSE,
        )
    }
}

/** True when this device supports Android Picture-in-Picture (API 26+ with system feature). */
internal fun Context.supportsLivePip(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

/**
 * True when the user has not revoked Picture-in-Picture permission for this app via AppOps.
 * Defaults to `true` if AppOps cannot be queried so the `IllegalStateException` guard around
 * the framework PiP calls remains authoritative.
 */
internal fun Context.isLivePipAllowed(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    val appOps = getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return true
    return runCatching {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
                Process.myUid(),
                packageName,
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
                Process.myUid(),
                packageName,
            )
        }
        mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT
    }.getOrDefault(true)
}

/**
 * Enters Picture-in-Picture mode on [activity] with a 16:9 aspect ratio and RemoteActions
 * appropriate for the active mode (channel up/down + close for live TV; close only for
 * recordings).
 *
 * Returns `true` when PiP entry was requested, `false` when unsupported, disallowed by AppOps,
 * rejected by the framework, or already in PiP.
 */
internal fun enterLivePipMode(
    activity: Activity,
    isRecording: Boolean = false,
    timeshift: LiveTimeshift = LiveTimeshift.Unavailable,
): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    if (!activity.supportsLivePip() || !activity.isLivePipAllowed() || activity.isInPictureInPictureMode) {
        return false
    }
    return try {
        activity.enterPictureInPictureMode(
            buildLivePipParams(
                context = activity,
                isRecording = isRecording,
                timeshift = timeshift,
                maxActions = activity.maxNumPictureInPictureActions,
            ),
        )
    } catch (e: IllegalStateException) {
        Log.w(PIP_LOG_TAG, "enterPictureInPictureMode rejected", e)
        false
    }
}

/** Updates PiP params on [activity] (API 26+) so RemoteActions stay current for the active mode. */
internal fun updateLivePipParams(
    activity: Activity,
    isRecording: Boolean = false,
    timeshift: LiveTimeshift = LiveTimeshift.Unavailable,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    if (!activity.supportsLivePip() || !activity.isLivePipAllowed()) return
    try {
        activity.setPictureInPictureParams(
            buildLivePipParams(
                context = activity,
                isRecording = isRecording,
                timeshift = timeshift,
                maxActions = activity.maxNumPictureInPictureActions,
            ),
        )
    } catch (e: IllegalStateException) {
        Log.w(PIP_LOG_TAG, "setPictureInPictureParams rejected", e)
    }
}

@RequiresApi(Build.VERSION_CODES.O)
internal fun buildLivePipParams(
    context: Context,
    isRecording: Boolean = false,
    timeshift: LiveTimeshift = LiveTimeshift.Unavailable,
    maxActions: Int = DEFAULT_MAX_PIP_ACTIONS,
): PictureInPictureParams {
    val builder = PictureInPictureParams.Builder()
        .setAspectRatio(Rational(16, 9))
        .setActions(buildPipRemoteActions(context, isRecording, timeshift, maxActions))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        builder.setSeamlessResizeEnabled(true)
    }
    return builder.build()
}

@RequiresApi(Build.VERSION_CODES.O)
private fun buildPipRemoteActions(
    context: Context,
    isRecording: Boolean,
    timeshift: LiveTimeshift,
    maxActions: Int,
): List<RemoteAction> =
    resolvePhonePipActions(
        isRecording = isRecording,
        timeshiftMode = timeshift.toPipMode(),
        maxActions = maxActions,
    ).map { kind ->
        when (kind) {
            PhonePipActionKind.CHANNEL_UP -> remoteAction(
                context = context,
                action = PipActionMapper.ACTION_CHANNEL_UP,
                requestCode = REQUEST_CODE_CHANNEL_UP,
                iconRes = R.drawable.ic_livetv_pip_channel_up,
                titleRes = R.string.livetv_phone_pip_channel_up,
            )
            PhonePipActionKind.CHANNEL_DOWN -> remoteAction(
                context = context,
                action = PipActionMapper.ACTION_CHANNEL_DOWN,
                requestCode = REQUEST_CODE_CHANNEL_DOWN,
                iconRes = R.drawable.ic_livetv_pip_channel_down,
                titleRes = R.string.livetv_phone_pip_channel_down,
            )
            PhonePipActionKind.PLAY -> remoteAction(
                context = context,
                action = ACTION_PIP_PLAY_PAUSE,
                requestCode = REQUEST_CODE_PLAY_PAUSE,
                iconRes = R.drawable.ic_livetv_pip_play,
                titleRes = R.string.livetv_phone_pip_play,
            )
            PhonePipActionKind.PAUSE -> remoteAction(
                context = context,
                action = ACTION_PIP_PLAY_PAUSE,
                requestCode = REQUEST_CODE_PLAY_PAUSE,
                iconRes = R.drawable.ic_livetv_pip_pause,
                titleRes = R.string.livetv_phone_pip_pause,
            )
            PhonePipActionKind.GO_TO_LIVE -> remoteAction(
                context = context,
                action = ACTION_PIP_GO_LIVE,
                requestCode = REQUEST_CODE_GO_LIVE,
                iconRes = R.drawable.ic_livetv_pip_go_live,
                titleRes = R.string.livetv_phone_pip_go_live,
            )
            PhonePipActionKind.CLOSE -> remoteAction(
                context = context,
                action = PipActionMapper.ACTION_CLOSE,
                requestCode = REQUEST_CODE_CLOSE,
                iconRes = R.drawable.ic_livetv_pip_close,
                titleRes = R.string.livetv_phone_pip_close,
            )
        }
    }

@RequiresApi(Build.VERSION_CODES.O)
private fun remoteAction(
    context: Context,
    action: String,
    requestCode: Int,
    iconRes: Int,
    titleRes: Int,
): RemoteAction {
    val intent = Intent(action).setPackage(context.packageName)
    val pendingIntent = PendingIntent.getBroadcast(
        context,
        requestCode,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val title = context.getString(titleRes)
    return RemoteAction(
        Icon.createWithResource(context, iconRes),
        title,
        title,
        pendingIntent,
    )
}
