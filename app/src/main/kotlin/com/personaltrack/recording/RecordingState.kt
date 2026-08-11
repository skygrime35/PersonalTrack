package com.personaltrack.recording

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Cross-component snapshot holder: [RecordingService] publishes into it as fixes come in, while
 * [RecordingControllerImpl], the tile and the UI only ever read it through [RecordingController.state].
 * A plain singleton (rather than a bound service) keeps the tile/UI decoupled from the service's
 * own lifecycle, which matters since the service can be killed and STICKY-restarted independently.
 */
internal object RecordingState {
    val snapshot = MutableStateFlow(RecordingSnapshot())
}
