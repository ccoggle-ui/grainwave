// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.annotation.RequiresApi
import app.grainwave.livetv.zap.PipActionMapper

private const val REQUEST_CODE_CHANNEL_UP: Int = 1001
private const val REQUEST_CODE_CHANNEL_DOWN: Int = 1002
private const val REQUEST_CODE_CLOSE: Int = 1003

/** True when this device supports Android Picture-in-Picture (API 26+ with system feature). */
internal fun Context.supportsLivePip(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

/**
 * Enters Picture-in-Picture mode on [activity] with a 16:9 aspect ratio and the three
 * Live TV RemoteActions ("Channel up", "Channel down", "Close").
 *
 * Returns `true` when PiP entry was requested, `false` when unsupported or already in PiP.
 */
internal fun enterLivePipMode(activity: Activity): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    if (!activity.supportsLivePip() || activity.isInPictureInPictureMode) return false
    return activity.enterPictureInPictureMode(buildLivePipParams(activity))
}

/** Updates PiP params on [activity] (API 26+) so RemoteActions stay current while in PiP. */
internal fun updateLivePipParams(activity: Activity) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    if (!activity.supportsLivePip()) return
    activity.setPictureInPictureParams(buildLivePipParams(activity))
}

@RequiresApi(Build.VERSION_CODES.O)
internal fun buildLivePipParams(context: Context): PictureInPictureParams {
    val builder = PictureInPictureParams.Builder()
        .setAspectRatio(Rational(16, 9))
        .setActions(buildPipRemoteActions(context))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        builder.setSeamlessResizeEnabled(true)
    }
    return builder.build()
}

@RequiresApi(Build.VERSION_CODES.O)
private fun buildPipRemoteActions(context: Context): List<RemoteAction> = listOf(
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
    remoteAction(
        context = context,
        action = PipActionMapper.ACTION_CLOSE,
        requestCode = REQUEST_CODE_CLOSE,
        iconRes = R.drawable.ic_livetv_pip_close,
        titleRes = R.string.livetv_phone_pip_close,
    ),
)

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
