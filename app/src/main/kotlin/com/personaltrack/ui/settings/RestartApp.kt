package com.personaltrack.ui.settings

import android.content.Context
import android.content.Intent

/**
 * Home-made ProcessPhoenix: after a restore, the [com.personaltrack.data.db.PersonalTrackDatabase]
 * instance held in [com.personaltrack.data.AppContainer] is stale (its file was replaced on disk),
 * so the whole process must die and relaunch rather than trying to swap it out live.
 */
fun restartApp(context: Context) {
    val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    val restartIntent = Intent.makeRestartActivityTask(launchIntent.component)
    context.startActivity(restartIntent)
    Runtime.getRuntime().exit(0)
}
