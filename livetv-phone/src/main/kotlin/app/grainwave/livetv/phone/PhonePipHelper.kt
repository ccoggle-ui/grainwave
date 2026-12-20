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
import app.grainwave.livetv.zap.PipActionMapper

private const val PIP_LOG_TAG: String = "LiveTvPhonePip"
private const val REQUEST_CODE_CHANNEL_UP: Int = 1001
private const val REQUEST_CODE_CHANNEL_DOWN: Int = 1002
private const val REQUEST_CODE_CLOSE: Int = 1003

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
): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    if (!activity.supportsLivePip() || !activity.isLivePipAllowed() || activity.isInPictureInPictureMode) {
        return false
    }
    return try {
        activity.enterPictureInPictureMode(buildLivePipParams(activity, isRecording))
    } catch (e: IllegalStateException) {
        Log.w(PIP_LOG_TAG, "enterPictureInPictureMode rejected", e)
        false
    }
}

/** Updates PiP params on [activity] (API 26+) so RemoteActions stay current for the active mode. */
internal fun updateLivePipParams(
    activity: Activity,
    isRecording: Boolean = false,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    if (!activity.supportsLivePip() || !activity.isLivePipAllowed()) return
    try {
        activity.setPictureInPictureParams(buildLivePipParams(activity, isRecording))
    } catch (e: IllegalStateException) {
        Log.w(PIP_LOG_TAG, "setPictureInPictureParams rejected", e)
    }
}

@RequiresApi(Build.VERSION_CODES.O)
internal fun buildLivePipParams(
    context: Context,
    isRecording: Boolean = false,
): PictureInPictureParams {
    val builder = PictureInPictureParams.Builder()
        .setAspectRatio(Rational(16, 9))
        .setActions(buildPipRemoteActions(context, isRecording))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        builder.setSeamlessResizeEnabled(true)
    }
    return builder.build()
}

@RequiresApi(Build.VERSION_CODES.O)
private fun buildPipRemoteActions(
    context: Context,
    isRecording: Boolean,
): List<RemoteAction> {
    val closeAction = remoteAction(
        context = context,
        action = PipActionMapper.ACTION_CLOSE,
        requestCode = REQUEST_CODE_CLOSE,
        iconRes = R.drawable.ic_livetv_pip_close,
        titleRes = R.string.livetv_phone_pip_close,
    )
    if (isRecording) return listOf(closeAction)
    return listOf(
        remoteAction(
            context = context,
            action = PipActionMapper.ACTION_CHANNEL_UP,
            requestCode = REQUEST_CODE_CHANNEL_UP,
            iconRes = R.drawable.ic_livetv_pip_channel_up,
            titleRes = R.string.livetv_phone_pip_channel_up,
        ),
        remoteAction(
            context = context,
            action = PipActionMapper.ACTION_CHANNEL_DOWN,
            requestCode = REQUEST_CODE_CHANNEL_DOWN,
            iconRes = R.drawable.ic_livetv_pip_channel_down,
            titleRes = R.string.livetv_phone_pip_channel_down,
        ),
        closeAction,
    )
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
