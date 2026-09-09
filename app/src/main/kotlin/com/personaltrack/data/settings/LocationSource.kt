package com.personaltrack.data.settings

/**
 * GPS fix provider used while recording (tracking-precision programme). FUSED (default) uses the
 * platform's fused location provider (GPS + network + sensor fusion); RAW_GPS forces the raw GNSS
 * chipset provider, trading battery and indoor/urban-canyon coverage for a fix untouched by fusion
 * smoothing.
 */
enum class LocationSource { FUSED, RAW_GPS }
