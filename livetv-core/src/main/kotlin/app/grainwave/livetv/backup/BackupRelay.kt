// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.backup

import app.grainwave.livetv.transfer.ConfigTransferApi
import app.grainwave.livetv.transfer.ConfigTransferCrypto
import app.grainwave.livetv.transfer.ConfigTransferCryptoException
import app.grainwave.livetv.transfer.ConfigTransferRepository
import app.grainwave.livetv.transfer.ConfigTransferResult
import app.grainwave.livetv.transfer.ConfigTransferValidator
import app.grainwave.livetv.transfer.CreateConfigRequest
import app.grainwave.livetv.transfer.ExportOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/** Uploaded backup relay code plus its one-time deletion handle. */
data class BackupRelayUploadResult(
    val formattedCode: String,
    val lookupId: String,
    val deleteToken: String,
    val expiresAtEpochSeconds: Long,
    val maxRedemptions: Int,
) {
    override fun toString(): String = "BackupRelayUploadResult([REDACTED])"
}

/** Sealed outcome of [BackupRelay.upload]. */
sealed interface BackupRelayUploadOutcome {
    data class Success(val result: BackupRelayUploadResult) : BackupRelayUploadOutcome

    /** Blob was empty or not a valid `GWBK` backup blob. */
    data object InvalidBlob : BackupRelayUploadOutcome

    /** Blob exceeded [BackupCodec.RELAY_MAX_BLOB_BYTES] (32 KiB) and must use file export. */
    data object TooLarge : BackupRelayUploadOutcome

    /** Every minted lookupId collided across all retry attempts. */
    data object CollisionExhausted : BackupRelayUploadOutcome

    data class RateLimited(val retryAfterSeconds: Long? = null) : BackupRelayUploadOutcome

    data class InvalidRequest(val status: Int) : BackupRelayUploadOutcome

    data object ServerUnavailable : BackupRelayUploadOutcome

    data object NetworkError : BackupRelayUploadOutcome
}

/** Redeemed opaque `GWBK` backup blob downloaded from the transfer relay. */
data class BackupRelayDownloadResult(
    val blob: ByteArray,
    val remainingRedemptions: Int,
    val expiresAtEpochSeconds: Long,
) {
    override fun equals(other: Any?): Boolean =
        other is BackupRelayDownloadResult &&
            blob.contentEquals(other.blob) &&
            remainingRedemptions == other.remainingRedemptions &&
            expiresAtEpochSeconds == other.expiresAtEpochSeconds

    override fun hashCode(): Int {
        var result = blob.contentHashCode()
        result = 31 * result + remainingRedemptions
        result = 31 * result + expiresAtEpochSeconds.hashCode()
        return result
    }

    override fun toString(): String =
        "BackupRelayDownloadResult(blob=***(${blob.size} bytes), " +
            "remainingRedemptions=$remainingRedemptions, expiresAtEpochSeconds=$expiresAtEpochSeconds)"
}

/** Sealed outcome of [BackupRelay.download]. */
sealed interface BackupRelayDownloadOutcome {
    data class Success(val result: BackupRelayDownloadResult) : BackupRelayDownloadOutcome

    /** The typed code is not a valid 14- or 16-character Crockford Base32 split code. */
    data object InvalidCode : BackupRelayDownloadOutcome

    /** Relay has no live entry under this lookupId (unknown, expired, revoked, or exhausted). */
    data object NotFound : BackupRelayDownloadOutcome

    /** Wrong code secret half, tampered relay ciphertext, or out-of-bounds relay parameters. */
    data object DecryptionFailed : BackupRelayDownloadOutcome

    /** Relay payload decrypted cleanly, but its bytes are not a `GWBK` backup blob. */
    data object NotABackup : BackupRelayDownloadOutcome

    data class RateLimited(val retryAfterSeconds: Long? = null) : BackupRelayDownloadOutcome

    data object ServerUnavailable : BackupRelayDownloadOutcome

    data object NetworkError : BackupRelayDownloadOutcome
}

/**
 * Carries a passphrase-encrypted `GWBK` backup blob over the existing Device Setup Transfer relay
 * (`https://codes.beaconops.io`) with zero wire-protocol or server changes.
 *
 * The `GWBK` blob (up to [BackupCodec.RELAY_MAX_BLOB_BYTES], 32 KiB) is wrapped in the relay's
 * standard split-code AES-256-GCM envelope ([ConfigTransferCrypto.encrypt]) under a 16-character
 * Crockford Base32 split code, using the same Hashcash proof-of-work, collision retry cap, TTL
 * window, and redemption limits (default 1 use, 1 hour expiry). Wrapping with the split-code
 * secret ensures the relay never even sees the inner `GWBK` header or ciphertext.
 */
class BackupRelay(
    private val api: ConfigTransferApi,
    private val kdfIterations: Int = ConfigTransferCrypto.DEFAULT_KDF_ITERATIONS,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    /**
     * Uploads [blob] to the transfer relay and returns a short split code the receiving device
     * can redeem with [download]. Defaults to 1 use and 1 hour expiry.
     */
    suspend fun upload(
        blob: ByteArray,
        ttlSeconds: Int = DEFAULT_TTL_SECONDS,
        maxRedemptions: Int = DEFAULT_MAX_REDEMPTIONS,
    ): BackupRelayUploadOutcome {
        if (blob.isEmpty() || !hasBackupMagic(blob)) {
            return BackupRelayUploadOutcome.InvalidBlob
        }
        if (!BackupCodec.fitsRelay(blob)) {
            return BackupRelayUploadOutcome.TooLarge
        }
        val effectiveTtl = ttlSeconds.coerceIn(ExportOptions.MIN_TTL_SECONDS, ExportOptions.MAX_TTL_SECONDS)
        val effectiveMaxRedemptions = maxRedemptions.coerceIn(1, ExportOptions.MAX_REDEMPTIONS_WITH_M3U)

        repeat(ConfigTransferRepository.MAX_UPLOAD_ATTEMPTS) {
            val code = ConfigTransferCrypto.generateSplitCode(includeM3u = true)
            val encrypted = withContext(computeDispatcher) {
                ConfigTransferCrypto.encrypt(
                    plaintext = blob,
                    lookupId = code.lookupId,
                    secret = code.secret,
                    iterations = kdfIterations,
                )
            }
            val challenge = when (val result = api.fetchChallenge()) {
                is ConfigTransferResult.Success -> result.data
                is ConfigTransferResult.RateLimited ->
                    return BackupRelayUploadOutcome.RateLimited(result.retryAfterSeconds)
                is ConfigTransferResult.InvalidRequest ->
                    return BackupRelayUploadOutcome.InvalidRequest(result.status)
                is ConfigTransferResult.NetworkError -> return BackupRelayUploadOutcome.NetworkError
                else -> return BackupRelayUploadOutcome.ServerUnavailable
            }
            if (challenge.difficulty !in 0..ConfigTransferCrypto.MAX_HASHCASH_DIFFICULTY_BITS) {
                return BackupRelayUploadOutcome.ServerUnavailable
            }
            val nonce = try {
                withContext(computeDispatcher) {
                    val job = currentCoroutineContext()[Job]
                    ConfigTransferCrypto.solveHashcash(
                        challenge = challenge.challenge,
                        difficultyBits = challenge.difficulty,
                        isCancelled = { job != null && !job.isActive },
                    )
                }
            } catch (error: CancellationException) {
                throw error
            }
            when (val created = api.createConfig(
                CreateConfigRequest(
                    lookupId = code.lookupId,
                    salt = ConfigTransferCrypto.encodeBase64(encrypted.salt),
                    ciphertext = ConfigTransferCrypto.encodeBase64(encrypted.ciphertext),
                    kdfIterations = kdfIterations,
                    schemaVersion = ConfigTransferValidator.SCHEMA_VERSION,
                    ttlSeconds = effectiveTtl,
                    maxRedemptions = effectiveMaxRedemptions,
                    challenge = challenge.challenge,
                    nonce = nonce,
                ),
            )) {
                is ConfigTransferResult.Success -> return BackupRelayUploadOutcome.Success(
                    BackupRelayUploadResult(
                        formattedCode = code.formattedCode,
                        lookupId = created.data.lookupId.takeIf { it.isNotBlank() } ?: code.lookupId,
                        deleteToken = created.data.deleteToken,
                        expiresAtEpochSeconds = created.data.expiresAt,
                        maxRedemptions = created.data.maxRedemptions.takeIf { it > 0 }
                            ?: effectiveMaxRedemptions,
                    ),
                )

                is ConfigTransferResult.Collision -> Unit
                is ConfigTransferResult.RateLimited ->
                    return BackupRelayUploadOutcome.RateLimited(created.retryAfterSeconds)
                is ConfigTransferResult.InvalidRequest ->
                    return BackupRelayUploadOutcome.InvalidRequest(created.status)
                is ConfigTransferResult.NetworkError -> return BackupRelayUploadOutcome.NetworkError
                else -> return BackupRelayUploadOutcome.ServerUnavailable
            }
        }
        return BackupRelayUploadOutcome.CollisionExhausted
    }

    /**
     * Redeems [codeInput] from the transfer relay (POST, never GET), unwraps the outer split-code
     * envelope, and returns the opaque `GWBK` backup blob ready for [BackupRepository.previewRestore]
     * and [BackupRepository.restore]. Never requires Pro.
     */
    suspend fun download(codeInput: String): BackupRelayDownloadOutcome {
        val parsed = ConfigTransferCrypto.parseSplitCode(codeInput)
            ?: return BackupRelayDownloadOutcome.InvalidCode
        val redeemed = when (val result = api.redeemConfig(parsed.lookupId)) {
            is ConfigTransferResult.Success -> result.data
            is ConfigTransferResult.NotFound -> return BackupRelayDownloadOutcome.NotFound
            is ConfigTransferResult.RateLimited ->
                return BackupRelayDownloadOutcome.RateLimited(result.retryAfterSeconds)
            is ConfigTransferResult.NetworkError -> return BackupRelayDownloadOutcome.NetworkError
            else -> return BackupRelayDownloadOutcome.ServerUnavailable
        }
        if (redeemed.kdfIterations !in ConfigTransferRepository.MIN_REDEEMED_KDF_ITERATIONS..ConfigTransferRepository.MAX_REDEEMED_KDF_ITERATIONS ||
            redeemed.salt.length !in 1..ConfigTransferRepository.MAX_REDEEMED_SALT_B64_LENGTH ||
            redeemed.ciphertext.length !in 1..ConfigTransferRepository.MAX_REDEEMED_CIPHERTEXT_B64_LENGTH
        ) {
            return BackupRelayDownloadOutcome.DecryptionFailed
        }
        val salt = try {
            ConfigTransferCrypto.decodeBase64(redeemed.salt)
        } catch (error: CancellationException) {
            throw error
        } catch (_: ConfigTransferCryptoException) {
            return BackupRelayDownloadOutcome.DecryptionFailed
        } catch (_: IllegalArgumentException) {
            return BackupRelayDownloadOutcome.DecryptionFailed
        }
        val ciphertext = try {
            ConfigTransferCrypto.decodeBase64(redeemed.ciphertext)
        } catch (error: CancellationException) {
            throw error
        } catch (_: ConfigTransferCryptoException) {
            return BackupRelayDownloadOutcome.DecryptionFailed
        } catch (_: IllegalArgumentException) {
            return BackupRelayDownloadOutcome.DecryptionFailed
        }
        if (salt.size != ConfigTransferCrypto.SALT_BYTES ||
            ciphertext.size !in ConfigTransferRepository.MIN_REDEEMED_CIPHERTEXT_BYTES..ConfigTransferRepository.MAX_REDEEMED_CIPHERTEXT_BYTES
        ) {
            return BackupRelayDownloadOutcome.DecryptionFailed
        }
        val blob = try {
            withContext(computeDispatcher) {
                ConfigTransferCrypto.decrypt(
                    salt = salt,
                    ciphertext = ciphertext,
                    lookupId = parsed.lookupId,
                    secret = parsed.secret,
                    iterations = redeemed.kdfIterations,
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: ConfigTransferCryptoException) {
            return BackupRelayDownloadOutcome.DecryptionFailed
        } catch (_: IllegalArgumentException) {
            return BackupRelayDownloadOutcome.DecryptionFailed
        }
        if (!hasBackupMagic(blob)) {
            return BackupRelayDownloadOutcome.NotABackup
        }
        return BackupRelayDownloadOutcome.Success(
            BackupRelayDownloadResult(
                blob = blob,
                remainingRedemptions = redeemed.remainingRedemptions,
                expiresAtEpochSeconds = redeemed.expiresAt,
            ),
        )
    }

    /** Revokes an uploaded backup code using its one-time delete token. */
    suspend fun delete(
        lookupId: String,
        deleteToken: String,
    ): ConfigTransferResult<Unit> = api.deleteConfig(lookupId, deleteToken)

    private fun hasBackupMagic(blob: ByteArray): Boolean {
        val magic = BackupCodec.MAGIC_BYTES
        if (blob.size < magic.size) return false
        for (i in magic.indices) {
            if (blob[i] != magic[i]) return false
        }
        return true
    }

    companion object {
        const val DEFAULT_TTL_SECONDS: Int = 3600
        const val DEFAULT_MAX_REDEMPTIONS: Int = 1
    }
}
