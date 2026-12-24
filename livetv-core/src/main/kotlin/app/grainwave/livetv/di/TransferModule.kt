// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import androidx.room.withTransaction
import app.grainwave.livetv.backup.BackupChannelStateStore
import app.grainwave.livetv.backup.BackupRelay
import app.grainwave.livetv.backup.BackupRepository
import app.grainwave.livetv.backup.RoomBackupChannelStateStore
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.data.LocalChannelIdAllocator
import app.grainwave.livetv.data.LocalIdTransactionRunner
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.transfer.ConfigTransferApi
import app.grainwave.livetv.transfer.ConfigTransferRepository
import app.grainwave.livetv.transfer.ConfigTransferSourceStore
import app.grainwave.livetv.transfer.KtorConfigTransferApi
import app.grainwave.livetv.transfer.RoomConfigTransferSourceStore
import app.grainwave.livetv.transfer.createConfigTransferHttpClient
import io.ktor.client.HttpClient
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

private val CONFIG_TRANSFER_HTTP_CLIENT = named("config_transfer_http_client")

/**
 * Koin definitions for Device Setup Transfer: the `codes.beaconops.io` API client on its own
 * timeout-pinned HTTP client, the Room-backed source store, and the export/preview/apply
 * orchestrator both apps' setup screens inject.
 *
 * Nothing is `createdAtStart`: `LiveTvCoreModuleTest` starts [liveTvCoreModule] on the JVM with
 * no Android context (and no app-provided `ServerRegistry`), so every definition here must stay
 * lazy until a ViewModel actually resolves the repository.
 */
val transferModule: Module = module {
    single<HttpClient>(CONFIG_TRANSFER_HTTP_CLIENT) { createConfigTransferHttpClient() }

    single<ConfigTransferApi> {
        KtorConfigTransferApi(httpClient = get(CONFIG_TRANSFER_HTTP_CLIENT))
    }

    single<ConfigTransferSourceStore> {
        RoomConfigTransferSourceStore(database = get<LiveTvDatabase>())
    }

    single {
        ConfigTransferRepository(
            api = get(),
            serverRegistry = get(),
            preferences = get(),
            sourceStore = get(),
            profileGate = get(),
            hiddenChannels = get(),
        )
    }

    single<BackupChannelStateStore> {
        val database: LiveTvDatabase = get()
        val gatewayRepo: ChannelRepository = get()
        RoomBackupChannelStateStore(
            liveCacheDao = database.liveCacheDao(),
            localChannelIdDao = database.localChannelIdDao(),
            localIdAllocator = LocalChannelIdAllocator(
                dao = database.localChannelIdDao(),
                transactionRunner = object : LocalIdTransactionRunner {
                    override suspend fun <T> runInTransaction(block: suspend () -> T): T =
                        database.withTransaction { block() }
                },
            ),
            gatewayScopeProvider = { gatewayRepo.currentScope() },
            gatewayFavoritesWriter = { ids -> gatewayRepo.setFavorites(ids) },
            gatewayChannelOrderWriter = { ids -> gatewayRepo.setChannelOrder(ids) },
        )
    }

    single {
        BackupRepository(
            entitlements = get(),
            serverRegistry = get(),
            preferences = get(),
            sourceStore = get(),
            channelStateStore = get(),
            hiddenChannels = get(),
            favoriteListsDao = get(),
        )
    }

    single {
        BackupRelay(api = get())
    }
}
