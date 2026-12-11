// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Shared time and number formatters for the phone Live TV screens.
 * Vector icons now come from `material-icons-extended` directly.
 */

/** `HH:mm` in the device locale, for programme times. */
internal fun formatPhoneClock(epochMs: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))

/** `EEE d MMM HH:mm` in the device locale, for reminder start times. */
internal fun formatPhoneDateTime(epochMs: Long): String =
    SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault()).format(Date(epochMs))

/** A whole channel number without a trailing `.0`; fractional numbers keep their decimals. */
internal fun formatPhoneChannelNumber(number: Double): String =
    if (number % 1.0 == 0.0) number.toLong().toString() else number.toString()
