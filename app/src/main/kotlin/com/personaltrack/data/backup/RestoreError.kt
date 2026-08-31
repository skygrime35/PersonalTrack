package com.personaltrack.data.backup

/**
 * Structured reasons [BackupManager.restore] can fail, for localizable UI: [RestoreResult.Failure]
 * carries `(error: RestoreError, detail: String?)`, mapped to a `settings_restore_error_*` string
 * resource per value.
 */
enum class RestoreError { READ, INVALID }
