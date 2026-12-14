// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide.custom

import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first

/** Outcome of mutating saved guide customization through [GuideCustomizationResolver]. */
sealed interface GuideCustomizationResult {
    /** The update was persisted to [LiveTvPreferences]. */
    data object Ok : GuideCustomizationResult

    /**
     * The caller does not currently hold [ProFeature.GUIDE_CUSTOMIZATION]. Saved preferences were
     * left untouched; UIs should open the Pro paywall.
     */
    data object NeedsPro : GuideCustomizationResult
}

/**
 * Pure resolution helper: returns [saved] while [ProFeature.GUIDE_CUSTOMIZATION] is held, or
 * [GuideCustomization.DEFAULT] otherwise.
 */
fun resolveGuideCustomization(
    saved: GuideCustomization,
    entitlements: Entitlements,
): GuideCustomization =
    if (entitlements.has(ProFeature.GUIDE_CUSTOMIZATION)) {
        saved
    } else {
        GuideCustomization.DEFAULT
    }

/**
 * Resolves device-local EPG guide customization against [Entitlements].
 *
 * When Pro ends, [effective] falls back to [GuideCustomization.DEFAULT] (the free step-7 palette,
 * fill style, standard density, default theme, no filters, no sports-only view, and no highlights).
 * Saved settings remain intact in [LiveTvPreferences] and take effect again automatically when Pro
 * resumes. Mutators require [ProFeature.GUIDE_CUSTOMIZATION] and return
 * [GuideCustomizationResult.NeedsPro] without modifying stored preferences when Pro is absent.
 */
class GuideCustomizationResolver(
    private val preferences: LiveTvPreferences,
    private val entitlements: Entitlements,
) {
    /** Saved device-local customization, regardless of Pro status. */
    val saved: Flow<GuideCustomization> = preferences.guideCustomization

    /**
     * Effective guide customization currently in force: [saved] while
     * [ProFeature.GUIDE_CUSTOMIZATION] is held, or [GuideCustomization.DEFAULT] otherwise.
     */
    val effective: Flow<GuideCustomization> =
        combine(preferences.guideCustomization, entitlements.isPro) { savedCustomization, _ ->
            resolveGuideCustomization(saved = savedCustomization, entitlements = entitlements)
        }.distinctUntilChanged()

    /** Effective customization using the latest cached [LiveTvPreferences.current] snapshot. */
    fun currentEffective(): GuideCustomization =
        resolveGuideCustomization(
            saved = preferences.current.guideCustomization,
            entitlements = entitlements,
        )

    /**
     * Persists [customization] when [ProFeature.GUIDE_CUSTOMIZATION] is held; otherwise returns
     * [GuideCustomizationResult.NeedsPro] without modifying saved preferences.
     */
    suspend fun set(customization: GuideCustomization): GuideCustomizationResult {
        if (!entitlements.has(ProFeature.GUIDE_CUSTOMIZATION)) {
            return GuideCustomizationResult.NeedsPro
        }
        preferences.setGuideCustomization(customization)
        return GuideCustomizationResult.Ok
    }

    /**
     * Applies [transform] to the currently saved customization and persists the result when
     * [ProFeature.GUIDE_CUSTOMIZATION] is held; otherwise returns
     * [GuideCustomizationResult.NeedsPro] without modifying saved preferences.
     */
    suspend fun update(
        transform: (GuideCustomization) -> GuideCustomization,
    ): GuideCustomizationResult {
        if (!entitlements.has(ProFeature.GUIDE_CUSTOMIZATION)) {
            return GuideCustomizationResult.NeedsPro
        }
        val currentSaved = preferences.guideCustomization.first()
        preferences.setGuideCustomization(transform(currentSaved))
        return GuideCustomizationResult.Ok
    }
}
