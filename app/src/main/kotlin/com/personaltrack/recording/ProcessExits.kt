package com.personaltrack.recording

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/** Android glue over `ActivityManager.getHistoricalProcessExitReasons` (API 30+); empty below or on failure. */
internal object ProcessExits {
    private const val MAX_ENTRIES = 5

    fun recent(context: Context): List<ExitRecord> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return runCatching {
            val manager = context.getSystemService(ActivityManager::class.java)
            manager.getHistoricalProcessExitReasons(context.packageName, 0, MAX_ENTRIES).map { ExitRecord(it.timestamp, it.reason) }
        }.getOrDefault(emptyList())
    }
}
