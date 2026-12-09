// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

/** Holds the search state for the TV search screen; the debounce runs on [viewModelScope]. */
class LiveSearchViewModel(
    search: LiveSearchFn,
    clock: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {
    val holder = LiveSearchStateHolder(search = search, scope = viewModelScope, clock = clock)
}
