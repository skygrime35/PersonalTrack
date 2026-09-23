package com.personaltrack.ui.common

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingCommand
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

/**
 * This flow while [state] has at least one subscriber, and nothing otherwise — with the same
 * [stopTimeoutMillis] grace `SharingStarted.WhileSubscribed` gives a `stateIn`, so a configuration
 * change or a quick tab switch does not restart it.
 *
 * For a ViewModel whose UI state is a [MutableStateFlow] written by an `init`-launched collector: that
 * collector lives as long as the ViewModel, including while its screen sits in the back stack or the
 * display is off, and anything live it combines in (the recording's [com.personaltrack.data.AppContainer.liveTrack])
 * would keep running for nobody. Gating that input on the screen's own subscription is what lets the
 * shared feed stop. The downstream simply stops receiving; it keeps its last value.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun <T> Flow<T>.whileObserved(
    state: MutableStateFlow<*>,
    stopTimeoutMillis: Long,
): Flow<T> =
    SharingStarted.WhileSubscribed(stopTimeoutMillis)
        .command(state.subscriptionCount)
        .map { it == SharingCommand.START }
        .distinctUntilChanged()
        .flatMapLatest { observed -> if (observed) this else emptyFlow() }
