// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.pro

import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProStore
import app.grainwave.pro.billing.PlayBillingProStore
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module

// GRAINWAVE-SEAM: play flavor — one Play Billing store instance backs both
// Pro interfaces, so entitlement checks and the paywall share state. The
// foss flavor provides the same-named module from src/foss instead.
val proStoreModule: Module = module {
    single<PlayBillingProStore> { PlayBillingProStore(androidContext()) }
    single<Entitlements> { get<PlayBillingProStore>() }
    single<ProStore> { get<PlayBillingProStore>() }
}
