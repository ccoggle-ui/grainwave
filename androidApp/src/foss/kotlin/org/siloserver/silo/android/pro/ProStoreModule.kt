// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.pro

import app.grainwave.livetv.pro.AllUnlockedEntitlements
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.NoBillingProStore
import app.grainwave.livetv.pro.ProStore
import org.koin.core.module.Module
import org.koin.dsl.module

// GRAINWAVE-SEAM: foss flavor — nothing to buy and no billing dependency;
// Pro is unlocked and the paywall links to fork support instead. The play
// flavor provides the same-named module from src/play instead.
private const val FORK_SUPPORT_URL = "https://github.com/ccoggle-ui/grainwave"

val proStoreModule: Module = module {
    single<Entitlements> { AllUnlockedEntitlements }
    single<ProStore> { NoBillingProStore(supportUrl = FORK_SUPPORT_URL) }
}
