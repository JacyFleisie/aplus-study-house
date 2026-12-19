package com.aplusstudyhouse.app.updater

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Fires a throttled update check when the app starts and exposes the result
 * so the startup prompt can show "Update available" right away. Results are
 * cached in [UpdateCheckCache]; the network call is skipped when the cache
 * is fresh, so this costs nothing for 6 hours after any successful check.
 *
 * Failures here are deliberately silent — the About screen still reports
 * errors when the user checks manually.
 */
object UpdateStartupChecker {
    private const val TAG = "UpdateStartupChecker"
    private const val PREFS = "update_prompt_prefs"
    private const val KEY_DISMISSED_VERSION = "dismissed_version"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _availableUpdate = MutableStateFlow<UpdateInfo?>(null)

    /** The update to prompt about, or null when none is available or dismissed. */
    val availableUpdate: StateFlow<UpdateInfo?> = _availableUpdate.asStateFlow()

    fun schedule(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            try {
                val cached = UpdateCheckCache.load(appContext)
                val cacheValid =
                    cached != null &&
                        cached.first.currentVersion == AppUpdater.currentVersion() &&
                        !UpdateCheckCache.isStale(cached.second)
                val info =
                    if (cacheValid) {
                        Log.d(TAG, "Cache fresh (age ${System.currentTimeMillis() - cached!!.second}ms), skipping check")
                        cached!!.first.toUpdateInfo()
                    } else {
                        Log.d(TAG, "Running startup update check")
                        val fresh = AppUpdater.checkForUpdate()
                        UpdateCheckCache.save(appContext, fresh)
                        Log.d(
                            TAG,
                            "Startup check done: available=${fresh.available} latest=${fresh.latestVersion}",
                        )
                        fresh
                    }
                publishIfPromptable(appContext, info)
            } catch (e: IOException) {
                // Network failures here are non-fatal by design: the update
                // check must never break app startup. The About screen
                // reports errors properly when the user checks manually.
                Log.e(TAG, "Startup update check failed (non-fatal)", e)
            }
        }
    }

    private fun publishIfPromptable(context: Context, info: UpdateInfo?) {
        if (info == null || !info.available) {
            _availableUpdate.value = null
            return
        }
        if (info.currentVersion != AppUpdater.currentVersion()) return
        if (isDismissed(context, info.latestVersion)) {
            Log.d(TAG, "Update ${info.latestVersion} was dismissed by the user")
            return
        }
        _availableUpdate.value = info
    }

    /** The user tapped "Later": do not show this version's prompt again. */
    fun dismiss(context: Context, version: String) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DISMISSED_VERSION, version)
            .apply()
        _availableUpdate.value = null
    }

    fun clearPrompt() {
        _availableUpdate.value = null
    }

    private fun isDismissed(context: Context, version: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DISMISSED_VERSION, null) == version
}
