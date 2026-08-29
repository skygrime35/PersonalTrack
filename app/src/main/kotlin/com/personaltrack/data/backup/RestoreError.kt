package com.personaltrack.data.backup

/**
 * Structured reasons [BackupManager.restore] can fail, for localizable UI.
 * [RestoreResult.Failure] still carries a free-text `reason` for now — a later change migrates it
 * to `(error: RestoreError, detail: String?)` and maps each value to a `settings_restore_error_*`
 * string resource; this type is added ahead of that migration to fix its shape.
 */
enum class RestoreError { READ, INVALID }
