// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import org.junit.Assert.assertNotNull
import org.junit.Test
import org.koin.dsl.koinApplication

/**
 * Smoke test for the seam both apps depend on: [liveTvCoreModule] is a valid
 * Koin module and a Koin application starts with it, exactly as `startKoin`
 * does at launch.
 *
 * `checkModules()`/`verify()` would be the natural assertion, but they live in
 * `io.insert-koin:koin-test`, which `gradle/libs.versions.toml` and
 * `gradle/verification-metadata.xml` do not carry yet. While the module is
 * empty there is nothing to verify, so starting the container is everything it
 * can prove; swap in `verify()` when the first definition lands together with
 * that artifact.
 */
class LiveTvCoreModuleTest {
    @Test
    fun `liveTvCoreModule starts a Koin application`() {
        val application = koinApplication { modules(liveTvCoreModule) }
        try {
            application.createEagerInstances()
            assertNotNull(application.koin)
        } finally {
            application.close()
        }
    }
}
