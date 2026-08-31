package com.personaltrack.data.gpx

/**
 * Structured reasons [GpxParser.parse] can fail, for localizable UI: [GpxParseOutcome.Failure]
 * carries `(error: GpxParseError, detail: String?)`, mapped to a `history_gpx_error_*` string
 * resource per value.
 */
enum class GpxParseError { NOT_XML, IO, NOT_GPX, EMPTY, NO_DATA }
