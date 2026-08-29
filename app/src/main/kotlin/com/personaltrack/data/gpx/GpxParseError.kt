package com.personaltrack.data.gpx

/**
 * Structured reasons [GpxParser.parse] can fail, for localizable UI. [GpxParseOutcome.Failure]
 * still carries a free-text `reason` for now — a later change migrates it to `(error:
 * GpxParseError, detail: String?)` and maps each value to a `history_gpx_error_*` string
 * resource; this type is added ahead of that migration to fix its shape.
 */
enum class GpxParseError { NOT_XML, IO, NOT_GPX, EMPTY, NO_DATA }
