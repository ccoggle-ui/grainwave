// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.pin

import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.transfer.ConfigTransferCrypto
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Result of verifying the app-wide Live TV PIN. */
sealed interface PinResult {
    data object Ok : PinResult

    data class Wrong(val remainingBeforePause: Int) : PinResult

    data class Paused(val untilEpochMs: Long) : PinResult
}

/**
 * In-memory unlock session for the app-wide Live TV PIN.
 *
 * Stays unlocked for [timeoutMs] (5 minutes by default) or until [lock] is called
 * (for example when the app goes to background).
 */
class LiveTvPinSession(
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val timeoutMs: Long = DEFAULT_UNLOCK_TIMEOUT_MS,
) {
    @Volatile
    private var unlockedAtMs: Long? = null

    fun unlock() {
        unlockedAtMs = nowMsProvider()
    }

    fun isUnlocked(): Boolean {
        val since = unlockedAtMs ?: return false
        val elapsed = nowMsProvider() - since
        if (elapsed < 0L || elapsed >= timeoutMs) {
            unlockedAtMs = null
            return false
        }
        return true
    }

    fun lock() {
        unlockedAtMs = null
    }

    companion object {
        const val DEFAULT_UNLOCK_TIMEOUT_MS: Long = 5L * 60L * 1000L
    }
}

/**
 * App-wide 4–8 digit Live TV PIN stored in [CredentialVault] under [APP_PIN_VAULT_REF]
 * as a PBKDF2-HMAC-SHA256 hash and random salt (never plain text).
 *
 * Enforces an exponential backoff pause after every 5 consecutive failed attempts
 * (30 s, doubling per failed round, capped at 15 min), persisted in the same vault
 * entry so app restarts do not reset lockout state.
 */
class LiveTvPin(
    private val credentialVault: CredentialVault,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val session: LiveTvPinSession = LiveTvPinSession(nowMsProvider = nowMsProvider),
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val secureRandom: SecureRandom = SecureRandom(),
    private val iterations: Int = DEFAULT_ITERATIONS,
) {
    private val mutex = Mutex()
    private val _isSet = MutableStateFlow(false)
    val isSet: StateFlow<Boolean> = _isSet.asStateFlow()

    /** Re-reads the vault entry and updates [isSet]. */
    suspend fun refresh(): Boolean =
        mutex.withLock {
            val present = decodeEntry(credentialVault.get(APP_PIN_VAULT_REF)) != null
            _isSet.value = present
            present
        }

    /** Sets (or replaces) the app-wide PIN, clearing any prior failure/pause state. */
    suspend fun set(newPin: String) {
        require(isValidPin(newPin)) { "PIN must be $MIN_PIN_LENGTH..$MAX_PIN_LENGTH digits" }
        mutex.withLock {
            writePinEntryLocked(newPin)
        }
    }

    /**
     * Sets the app-wide PIN only if none is currently stored; returns `true` if written.
     * Used by idempotent legacy migration so a concurrently set PIN is never overwritten.
     */
    internal suspend fun setIfUnset(newPin: String): Boolean {
        if (!isValidPin(newPin)) return false
        return mutex.withLock {
            if (decodeEntry(credentialVault.get(APP_PIN_VAULT_REF)) != null) {
                _isSet.value = true
                false
            } else {
                writePinEntryLocked(newPin)
                true
            }
        }
    }

    /** Verifies [old] and, if [PinResult.Ok], updates the PIN to [new]. */
    suspend fun change(
        old: String,
        new: String,
    ): PinResult {
        require(isValidPin(new)) { "PIN must be $MIN_PIN_LENGTH..$MAX_PIN_LENGTH digits" }
        return mutex.withLock {
            val check = verifyLocked(old)
            if (check !is PinResult.Ok) return@withLock check
            writePinEntryLocked(new)
            PinResult.Ok
        }
    }

    /** Verifies [currentPin] and, if [PinResult.Ok], deletes the PIN and locks the session. */
    suspend fun clear(currentPin: String): PinResult =
        mutex.withLock {
            val check = verifyLocked(currentPin)
            if (check !is PinResult.Ok) return@withLock check
            credentialVault.delete(APP_PIN_VAULT_REF)
            _isSet.value = false
            session.lock()
            PinResult.Ok
        }

    /** Verifies [pin] against the stored hash, enforcing persistent lockout pauses. */
    suspend fun verify(pin: String): PinResult =
        mutex.withLock {
            verifyLocked(pin)
        }

    fun isUnlocked(): Boolean = session.isUnlocked()

    fun lock() = session.lock()

    private suspend fun verifyLocked(pin: String): PinResult {
        val raw = credentialVault.get(APP_PIN_VAULT_REF)
        val entry = decodeEntry(raw)
        if (entry == null) {
            _isSet.value = false
            return PinResult.Wrong(MAX_ATTEMPTS_PER_ROUND)
        }
        _isSet.value = true

        val nowMs = nowMsProvider()
        if (entry.pauseUntilMs > nowMs) {
            return PinResult.Paused(untilEpochMs = entry.pauseUntilMs)
        }

        val matches =
            if (isValidPin(pin)) {
                val actualHash = deriveHash(pin, entry.salt, entry.iterations)
                MessageDigest.isEqual(entry.hash, actualHash)
            } else {
                false
            }

        if (matches) {
            if (entry.failures != 0 || entry.pauseUntilMs != 0L) {
                writeEntryLocked(entry.copy(failures = 0, pauseUntilMs = 0L))
            }
            session.unlock()
            return PinResult.Ok
        }

        val nextFailures = entry.failures + 1
        val remainder = nextFailures % MAX_ATTEMPTS_PER_ROUND
        return if (remainder == 0) {
            val round = nextFailures / MAX_ATTEMPTS_PER_ROUND
            val shift = (round - 1).coerceIn(0, 10)
            val pauseDurationMs = minOf(MAX_PAUSE_MS, BASE_PAUSE_MS shl shift)
            val nextPauseUntilMs = nowMs + pauseDurationMs
            writeEntryLocked(entry.copy(failures = nextFailures, pauseUntilMs = nextPauseUntilMs))
            PinResult.Paused(untilEpochMs = nextPauseUntilMs)
        } else {
            val remaining = MAX_ATTEMPTS_PER_ROUND - remainder
            writeEntryLocked(entry.copy(failures = nextFailures, pauseUntilMs = 0L))
            PinResult.Wrong(remainingBeforePause = remaining)
        }
    }

    private suspend fun writePinEntryLocked(pin: String) {
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val hash = deriveHash(pin, salt, iterations)
        writeEntryLocked(
            StoredPinEntry(
                hash = hash,
                salt = salt,
                iterations = iterations,
                failures = 0,
                pauseUntilMs = 0L,
            ),
        )
        _isSet.value = true
    }

    private suspend fun writeEntryLocked(entry: StoredPinEntry) {
        credentialVault.put(
            ref = APP_PIN_VAULT_REF,
            values = mapOf(
                KEY_HASH to ConfigTransferCrypto.encodeBase64(entry.hash),
                KEY_SALT to ConfigTransferCrypto.encodeBase64(entry.salt),
                KEY_ITERATIONS to entry.iterations.toString(),
                KEY_FAILURES to entry.failures.toString(),
                KEY_PAUSE_UNTIL_MS to entry.pauseUntilMs.toString(),
            ),
        )
    }

    private suspend fun deriveHash(
        pin: String,
        salt: ByteArray,
        iterations: Int,
    ): ByteArray =
        withContext(computeDispatcher) {
            ConfigTransferCrypto.deriveKey(
                secret = pin,
                salt = salt,
                iterations = iterations,
            )
        }

    private fun decodeEntry(raw: Map<String, String>?): StoredPinEntry? {
        if (raw == null) return null
        val hashB64 = raw[KEY_HASH]?.takeIf { it.isNotBlank() } ?: return null
        val saltB64 = raw[KEY_SALT]?.takeIf { it.isNotBlank() } ?: return null
        val entryIterations = raw[KEY_ITERATIONS]?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_ITERATIONS
        val failures = (raw[KEY_FAILURES]?.toIntOrNull() ?: 0).coerceAtLeast(0)
        val pauseUntilMs = (raw[KEY_PAUSE_UNTIL_MS]?.toLongOrNull() ?: 0L).coerceAtLeast(0L)
        return try {
            val hash = ConfigTransferCrypto.decodeBase64(hashB64)
            val salt = ConfigTransferCrypto.decodeBase64(saltB64)
            if (hash.isEmpty() || salt.isEmpty()) null
            else StoredPinEntry(hash, salt, entryIterations, failures, pauseUntilMs)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private data class StoredPinEntry(
        val hash: ByteArray,
        val salt: ByteArray,
        val iterations: Int,
        val failures: Int,
        val pauseUntilMs: Long,
    )

    companion object {
        const val APP_PIN_VAULT_REF: String = "app-pin"
        const val MIN_PIN_LENGTH: Int = 4
        const val MAX_PIN_LENGTH: Int = 8
        const val MAX_ATTEMPTS_PER_ROUND: Int = 5
        const val BASE_PAUSE_MS: Long = 30_000L
        const val MAX_PAUSE_MS: Long = 15L * 60L * 1000L

        private const val SALT_BYTES: Int = 16
        private const val DEFAULT_ITERATIONS: Int = 100_000

        private const val KEY_HASH: String = "hash"
        private const val KEY_SALT: String = "salt"
        private const val KEY_ITERATIONS: String = "iterations"
        private const val KEY_FAILURES: String = "failures"
        private const val KEY_PAUSE_UNTIL_MS: String = "pauseUntilMs"

        fun isValidPin(pin: String): Boolean =
            pin.length in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it in '0'..'9' }
    }
}
