// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.guide.GuideEffectSink
import app.grainwave.livetv.source.SourceCapabilities
import kotlinx.coroutines.channels.Channel

/** One request the guide state machine raised for the phone host to perform. */
internal sealed interface PhoneGuideEffect {
    /** Play [channelId]. The host finds the channel's name from the guide state. */
    data class Tune(val channelId: Int) : PhoneGuideEffect

    /** Save a reminder for [programme] on [channelId]. */
    data class Reminder(val channelId: String, val programme: GuideProgrammeDto) : PhoneGuideEffect

    /** Open the channel actions sheet; [programme] is the cell under the long press, if any. */
    data class Actions(val channelId: String, val programme: GuideProgrammeDto?) : PhoneGuideEffect
}

/**
 * Queues the state machine's requests for [LiveTvPhoneRoot], which is the only consumer.
 *
 * The machine calls these from its own coroutine; the root drains [events] in one
 * `LaunchedEffect`, so every request is handled once and in order.
 */
internal class PhoneGuideEffects(
    private val capabilitiesFor: (String) -> SourceCapabilities = ::capabilitiesForChannel,
) : GuideEffectSink {
    val events = Channel<PhoneGuideEffect>(Channel.BUFFERED)

    override fun tuneChannel(channelId: Int, channelName: String, displayNumber: String, logoUrl: String?) {
        events.trySend(PhoneGuideEffect.Tune(channelId))
    }

    override fun requestReminder(channelId: String, channelName: String, programme: GuideProgrammeDto) {
        if (!capabilitiesFor(channelId).canReminders) return
        events.trySend(PhoneGuideEffect.Reminder(channelId = channelId, programme = programme))
    }

    override fun showChannelActions(channelId: String, programme: GuideProgrammeDto?) {
        events.trySend(PhoneGuideEffect.Actions(channelId = channelId, programme = programme))
    }
}
