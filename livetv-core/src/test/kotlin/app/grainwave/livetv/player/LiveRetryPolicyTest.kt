// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every branch of [LiveRetryPolicy], with the exact backoff values the plan pins:
 * URL refreshes at 0/1/2/4/8 s, at most five inside 60 s; one refresh after a
 * 401/403; `Retry-After` (default 3 s), at most three times, after a 503; and no
 * retry at all after a 429.
 */
class LiveRetryPolicyTest {
    private val policy = LiveRetryPolicy()

    // ---- IO / EOF / behind-live-window: re-issue the URL and re-prepare ----------

    @Test
    fun `first io failure re-requests the url immediately`() {
        val decision = policy.decide(LiveFailure(LiveFailureKind.IO), LiveRetryHistory(), nowMs = 1_000L)

        assertTrue(decision is LiveRetryDecision.Retry)
        decision as LiveRetryDecision.Retry
        assertEquals(0L, decision.delayMs)
        assertTrue(decision.refreshUrl)
        assertEquals(1, decision.attempt)
        assertEquals(5, decision.maxAttempts)
        assertEquals(1, decision.history.urlRefreshCount)
        assertEquals(1_000L, decision.history.urlRefreshWindowStartMs)
    }

    @Test
    fun `url refreshes back off zero one two four eight seconds`() {
        val delays = mutableListOf<Long>()
        var history = LiveRetryHistory()
        var now = 0L
        repeat(5) {
            val decision = policy.decide(LiveFailure(LiveFailureKind.IO), history, now) as LiveRetryDecision.Retry
            delays += decision.delayMs
            history = decision.history
            now += decision.delayMs
        }

        assertEquals(listOf(0L, 1_000L, 2_000L, 4_000L, 8_000L), delays)
        assertEquals(5, history.urlRefreshCount)
        // The window starts at the first failure and is never restarted by a later one.
        assertEquals(0L, history.urlRefreshWindowStartMs)
    }

    @Test
    fun `sixth url refresh fails the channel`() {
        val history = LiveRetryHistory(urlRefreshCount = 5, urlRefreshWindowStartMs = 0L)

        val decision = policy.decide(LiveFailure(LiveFailureKind.IO), history, nowMs = 15_000L)

        assertEquals(LiveRetryDecision.GiveUp(LiveErrorKind.UpstreamUnavailable), decision)
    }

    @Test
    fun `url refresh window closes after sixty seconds`() {
        val history = LiveRetryHistory(urlRefreshCount = 2, urlRefreshWindowStartMs = 1_000L)

        val justInside = policy.decide(LiveFailure(LiveFailureKind.IO), history, nowMs = 1_000L + 59_999L)
        val atTheEdge = policy.decide(LiveFailure(LiveFailureKind.IO), history, nowMs = 1_000L + 60_000L)

        assertTrue(justInside is LiveRetryDecision.Retry)
        assertEquals(LiveRetryDecision.GiveUp(LiveErrorKind.UpstreamUnavailable), atTheEdge)
    }

    @Test
    fun `eof and behind live window share the url refresh path`() {
        val eof = policy.decide(LiveFailure(LiveFailureKind.EOF), LiveRetryHistory(), nowMs = 0L)
        val behindLiveWindow =
            policy.decide(LiveFailure(LiveFailureKind.BEHIND_LIVE_WINDOW), LiveRetryHistory(), nowMs = 0L)

        assertEquals(
            LiveRetryDecision.Retry(0L, refreshUrl = true, attempt = 1, maxAttempts = 5, history = LiveRetryHistory(urlRefreshCount = 1, urlRefreshWindowStartMs = 0L)),
            eof,
        )
        assertEquals(eof, behindLiveWindow)
    }

    // ---- 401 / 403: one fresh URL, no wait --------------------------------------

    @Test
    fun `unauthorized re-requests the url once`() {
        val first = policy.decide(LiveFailure(LiveFailureKind.UNAUTHORIZED), LiveRetryHistory(), nowMs = 0L)
        val second =
            policy.decide(
                LiveFailure(LiveFailureKind.UNAUTHORIZED),
                LiveRetryHistory(authRefreshCount = 1),
                nowMs = 0L,
            )

        assertEquals(
            LiveRetryDecision.Retry(0L, refreshUrl = true, attempt = 1, maxAttempts = 1, history = LiveRetryHistory(authRefreshCount = 1)),
            first,
        )
        assertEquals(LiveRetryDecision.GiveUp(LiveErrorKind.StreamUnauthorized), second)
    }

    @Test
    fun `forbidden shares the unauthorized budget`() {
        val first = policy.decide(LiveFailure(LiveFailureKind.FORBIDDEN), LiveRetryHistory(), nowMs = 0L)
        val second =
            policy.decide(
                LiveFailure(LiveFailureKind.FORBIDDEN),
                LiveRetryHistory(authRefreshCount = 1),
                nowMs = 0L,
            )

        assertTrue(first is LiveRetryDecision.Retry)
        assertEquals(LiveRetryDecision.GiveUp(LiveErrorKind.StreamUnauthorized), second)
    }

    @Test
    fun `not enabled is never retried`() {
        val decision = policy.decide(LiveFailure(LiveFailureKind.NOT_ENABLED), LiveRetryHistory(), nowMs = 0L)

        assertEquals(LiveRetryDecision.GiveUp(LiveErrorKind.NotEnabled), decision)
    }

    // ---- 503: wait Retry-After, reuse the URL, at most three times --------------

    @Test
    fun `unavailable waits the retry after hint`() {
        val decision =
            policy.decide(
                LiveFailure(LiveFailureKind.UNAVAILABLE, retryAfterMs = 5_000L, status = 503),
                LiveRetryHistory(),
                nowMs = 0L,
            )

        assertEquals(
            LiveRetryDecision.Retry(5_000L, refreshUrl = false, attempt = 1, maxAttempts = 3, history = LiveRetryHistory(unavailableRetryCount = 1)),
            decision,
        )
    }

    @Test
    fun `unavailable defaults to three seconds without a hint`() {
        val decision =
            policy.decide(LiveFailure(LiveFailureKind.UNAVAILABLE, status = 503), LiveRetryHistory(), nowMs = 0L)

        assertEquals(3_000L, (decision as LiveRetryDecision.Retry).delayMs)
        assertFalse(decision.refreshUrl)
    }

    @Test
    fun `unavailable gives up after three retries`() {
        val third =
            policy.decide(
                LiveFailure(LiveFailureKind.UNAVAILABLE),
                LiveRetryHistory(unavailableRetryCount = 3),
                nowMs = 0L,
            )

        assertEquals(LiveRetryDecision.GiveUp(LiveErrorKind.UpstreamUnavailable), third)
    }

    @Test
    fun `the three budgets are counted separately`() {
        val history =
            LiveRetryHistory(
                urlRefreshCount = 4,
                urlRefreshWindowStartMs = 0L,
                authRefreshCount = 1,
                unavailableRetryCount = 2,
            )

        val unavailable = policy.decide(LiveFailure(LiveFailureKind.UNAVAILABLE), history, nowMs = 1_000L)

        assertEquals(3, (unavailable as LiveRetryDecision.Retry).attempt)
        assertEquals(3, unavailable.history.unavailableRetryCount)
        assertEquals(4, unavailable.history.urlRefreshCount)
    }

    // ---- 429 and the terminal kinds ---------------------------------------------

    @Test
    fun `stream limit is never retried and keeps the relay reason`() {
        val decision =
            policy.decide(
                LiveFailure(LiveFailureKind.STREAM_LIMIT, reason = "user_limit_reached", status = 429),
                LiveRetryHistory(),
                nowMs = 0L,
            )

        assertEquals(LiveRetryDecision.GiveUp(LiveErrorKind.StreamLimit("user_limit_reached")), decision)
    }

    @Test
    fun `stream limit without a reason falls back to the status`() {
        val withStatus =
            policy.decide(LiveFailure(LiveFailureKind.STREAM_LIMIT, status = 429), LiveRetryHistory(), nowMs = 0L)
        val withoutStatus =
            policy.decide(LiveFailure(LiveFailureKind.STREAM_LIMIT), LiveRetryHistory(), nowMs = 0L)

        assertEquals(LiveRetryDecision.GiveUp(LiveErrorKind.StreamLimit("http_429")), withStatus)
        assertEquals(LiveRetryDecision.GiveUp(LiveErrorKind.StreamLimit("stream_limit")), withoutStatus)
    }

    @Test
    fun `not found and unknown fail immediately`() {
        val notFound = policy.decide(LiveFailure(LiveFailureKind.NOT_FOUND), LiveRetryHistory(), nowMs = 0L)
        val unknown =
            policy.decide(LiveFailure(LiveFailureKind.UNKNOWN, reason = "boom"), LiveRetryHistory(), nowMs = 0L)

        assertEquals(LiveRetryDecision.GiveUp(LiveErrorKind.Unexpected("not_found")), notFound)
        assertEquals(LiveRetryDecision.GiveUp(LiveErrorKind.Unexpected("boom")), unknown)
    }

    // ---- Retry-After parsing ----------------------------------------------------

    @Test
    fun `retry after parses delta seconds only`() {
        assertEquals(3_000L, LiveRetryPolicy.retryAfterMs("3"))
        assertEquals(12_000L, LiveRetryPolicy.retryAfterMs(" 12 "))
        assertEquals(0L, LiveRetryPolicy.retryAfterMs("0"))
        assertNull(LiveRetryPolicy.retryAfterMs(null))
        assertNull(LiveRetryPolicy.retryAfterMs(""))
        assertNull(LiveRetryPolicy.retryAfterMs("   "))
        assertNull(LiveRetryPolicy.retryAfterMs("-1"))
        assertNull(LiveRetryPolicy.retryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT"))
    }

    // ---- Classification of the two HTTP surfaces --------------------------------

    @Test
    fun `stream status classification`() {
        assertEquals(LiveFailureKind.UNAUTHORIZED, LiveRetryPolicy.failureForStreamStatus(401).kind)
        assertEquals(LiveFailureKind.FORBIDDEN, LiveRetryPolicy.failureForStreamStatus(403).kind)
        assertEquals(LiveFailureKind.NOT_FOUND, LiveRetryPolicy.failureForStreamStatus(404).kind)
        assertEquals(
            LiveFailureKind.STREAM_LIMIT,
            LiveRetryPolicy.failureForStreamStatus(429, reason = "global_limit_reached").kind,
        )
        assertEquals(
            "global_limit_reached",
            LiveRetryPolicy.failureForStreamStatus(429, reason = "global_limit_reached").reason,
        )
        assertEquals(LiveFailureKind.UNAVAILABLE, LiveRetryPolicy.failureForStreamStatus(503).kind)
        assertEquals(LiveFailureKind.UNAVAILABLE, LiveRetryPolicy.failureForStreamStatus(502).kind)
        assertEquals(
            5_000L,
            LiveRetryPolicy.failureForStreamStatus(503, retryAfterMs = 5_000L).retryAfterMs,
        )
        assertEquals(LiveFailureKind.UNKNOWN, LiveRetryPolicy.failureForStreamStatus(400).kind)
        assertEquals(400, LiveRetryPolicy.failureForStreamStatus(400).status)
    }

    @Test
    fun `issuance status classification`() {
        assertEquals(
            LiveFailureKind.NOT_ENABLED,
            LiveRetryPolicy.failureForIssuance(403, "livetv_not_enabled").kind,
        )
        assertEquals(
            LiveFailureKind.FORBIDDEN,
            LiveRetryPolicy.failureForIssuance(403, "permission_denied").kind,
        )
        assertEquals(LiveFailureKind.UNAUTHORIZED, LiveRetryPolicy.failureForIssuance(401, "invalid_credential").kind)
        assertEquals(LiveFailureKind.NOT_FOUND, LiveRetryPolicy.failureForIssuance(404, "not_found").kind)
        assertEquals(
            LiveFailureKind.STREAM_LIMIT,
            LiveRetryPolicy.failureForIssuance(429, "rate_limited").kind,
        )
        assertEquals(
            LiveFailureKind.UNAVAILABLE,
            LiveRetryPolicy.failureForIssuance(503, "catalog_unavailable").kind,
        )
        assertEquals(LiveFailureKind.UNKNOWN, LiveRetryPolicy.failureForIssuance(400, "invalid_request").kind)
    }
}
