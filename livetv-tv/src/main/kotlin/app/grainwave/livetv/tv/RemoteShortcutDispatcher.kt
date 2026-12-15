// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalViewConfiguration
import app.grainwave.livetv.remote.RemoteAction
import app.grainwave.livetv.remote.RemoteButton
import app.grainwave.livetv.remote.RemoteShortcutResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Handles short-press and long-press remote shortcuts for TV surfaces (live player and guide).
 *
 * Buttons whose effective action is [RemoteAction.DEFAULT] are never intercepted: free users and
 * unassigned buttons pass straight through to today's key handling with no delay. When a long-press
 * shortcut is active for a key, `KeyDown` starts a hold timer matching the system long-press
 * timeout; releasing early invokes the key's short-press shortcut (or [onShortDefaultFallback] when
 * short press stays on [RemoteAction.DEFAULT], e.g. digit `0` during live playback).
 */
internal class RemoteShortcutKeyHandler(
    private val scope: CoroutineScope,
    private val longPressTimeoutMs: Long,
    private val resolveAction: (RemoteButton) -> RemoteAction,
    private val onAction: (RemoteAction) -> Unit,
    private val onShortDefaultFallback: (keyCode: Int) -> Unit = {},
) {
    private var activeKeyCode: Int? = null
    private var longPressJob: Job? = null
    private var longPressed: Boolean = false

    /** Cancels any pending long-press timer (e.g. when an overlay opens or the host disposes). */
    fun cancel() {
        longPressJob?.cancel()
        longPressJob = null
        activeKeyCode = null
        longPressed = false
    }

    /**
     * Processes [event] and returns `true` when consumed by a remote shortcut.
     *
     * Pass [allowLong0] = `false` while channel digits are pending in the number-entry buffer so
     * typing multi-digit channels like `10` or `205` never waits on a long-press timer.
     */
    fun onKeyEvent(
        event: KeyEvent,
        allowLong0: Boolean = true,
    ): Boolean {
        val native = event.nativeKeyEvent
        val keyCode = native.keyCode
        val shortButton = RemoteButton.shortPressForKeyCode(keyCode)
        val longButton = RemoteButton.longPressForKeyCode(keyCode)
        if (shortButton == null && longButton == null) return false

        if (longButton == RemoteButton.LONG_0 && !allowLong0) {
            if (activeKeyCode == keyCode) cancel()
            return false
        }

        val shortAction = shortButton?.let(resolveAction) ?: RemoteAction.DEFAULT
        val longAction = longButton?.let(resolveAction) ?: RemoteAction.DEFAULT

        if (shortAction == RemoteAction.DEFAULT && longAction == RemoteAction.DEFAULT) {
            if (activeKeyCode == keyCode) cancel()
            return false
        }

        // Only a short-press shortcut is configured on this key: dispatch on initial KeyDown.
        if (longAction == RemoteAction.DEFAULT) {
            return when (event.type) {
                KeyEventType.KeyDown -> {
                    if (native.repeatCount == 0 && !native.isLongPress && shortAction != RemoteAction.NONE) {
                        onAction(shortAction)
                    }
                    true
                }
                KeyEventType.KeyUp -> true
                else -> false
            }
        }

        // A long-press shortcut is active on this key: distinguish hold vs short release.
        return when (event.type) {
            KeyEventType.KeyDown -> {
                if (native.repeatCount == 0 && !native.isLongPress) {
                    cancel()
                    activeKeyCode = keyCode
                    longPressed = false
                    longPressJob = scope.launch {
                        delay(longPressTimeoutMs)
                        longPressJob = null
                        longPressed = true
                        val currentLongAction = longButton?.let(resolveAction) ?: RemoteAction.DEFAULT
                        if (currentLongAction != RemoteAction.DEFAULT && currentLongAction != RemoteAction.NONE) {
                            onAction(currentLongAction)
                        }
                    }
                } else if (activeKeyCode == keyCode && !longPressed) {
                    longPressJob?.cancel()
                    longPressJob = null
                    longPressed = true
                    if (longAction != RemoteAction.NONE) {
                        onAction(longAction)
                    }
                } else if (activeKeyCode == null) {
                    // Handles synthetic long-press events (e.g. `input keyevent --longpress`) that
                    // arrive with FLAG_LONG_PRESS or repeatCount > 0 without an earlier repeat 0.
                    activeKeyCode = keyCode
                    longPressed = true
                    if (longAction != RemoteAction.NONE) {
                        onAction(longAction)
                    }
                }
                true
            }
            KeyEventType.KeyUp -> {
                if (activeKeyCode != keyCode) return false
                val wasLongPressed = longPressed
                cancel()
                if (!wasLongPressed) {
                    when (shortAction) {
                        RemoteAction.NONE -> Unit
                        RemoteAction.DEFAULT -> onShortDefaultFallback(keyCode)
                        else -> onAction(shortAction)
                    }
                }
                true
            }
            else -> false
        }
    }
}

@Composable
internal fun rememberRemoteShortcutKeyHandler(
    resolver: RemoteShortcutResolver,
    savedAssignments: Map<RemoteButton, RemoteAction>,
    onAction: (RemoteAction) -> Unit,
    onShortDefaultFallback: (keyCode: Int) -> Unit = {},
): RemoteShortcutKeyHandler {
    val scope = rememberCoroutineScope()
    val longPressTimeoutMs = LocalViewConfiguration.current.longPressTimeoutMillis
    val latestResolver by rememberUpdatedState(resolver)
    val latestSaved by rememberUpdatedState(savedAssignments)
    val latestOnAction by rememberUpdatedState(onAction)
    val latestShortFallback by rememberUpdatedState(onShortDefaultFallback)
    val handler = remember(scope, longPressTimeoutMs) {
        RemoteShortcutKeyHandler(
            scope = scope,
            longPressTimeoutMs = longPressTimeoutMs,
            resolveAction = { button -> latestResolver.effectiveAction(button, latestSaved) },
            onAction = { action -> latestOnAction(action) },
            onShortDefaultFallback = { keyCode -> latestShortFallback(keyCode) },
        )
    }
    DisposableEffect(handler) {
        onDispose { handler.cancel() }
    }
    return handler
}
