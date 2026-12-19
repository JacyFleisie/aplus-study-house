package com.aplusstudyhouse.app.updater

import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch

private const val TAG = "UpdateAvailablePrompt"

/**
 * Shows a dialog at app start when [UpdateStartupChecker] found a newer
 * release. The user can install right away or tap "Later" (that version
 * will not prompt again).
 */
@Composable
fun UpdateAvailablePromptHost() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val update by UpdateStartupChecker.availableUpdate.collectAsState()

    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var message by remember { mutableStateOf<String?>(null) }
    var installLaunched by remember { mutableStateOf(false) }

    val info = update ?: return
    if (installLaunched) return

    fun install() {
        val url = info.downloadUrl ?: run {
            message = "This update has no download file yet. Please check again later."
            return
        }
        downloading = true
        progress = 0f
        message = null
        scope.launch {
            try {
                val file = AppUpdater.downloadApk(context, url) { p -> progress = p }
                progress = 0.95f
                AppUpdater.installApk(context, file)
                progress = 1f
                downloading = false
                installLaunched = true
                UpdateStartupChecker.clearPrompt()
            } catch (e: Exception) {
                Log.e(TAG, "Update download/install failed", e)
                downloading = false
                message = e.message ?: "Update failed. Please try again."
            }
        }
    }

    AlertDialog(
        onDismissRequest = {
            if (!downloading) UpdateStartupChecker.dismiss(context, info.latestVersion)
        },
        title = { Text("Update available") },
        text = {
            Column {
                Text("Version ${info.latestVersion} is ready to install. You have version ${info.currentVersion}.")
                if (info.apkSizeBytes > 0) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Download size: %.1f MB".format(info.apkSizeBytes / (1024.0 * 1024.0)),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (downloading) {
                    Spacer(Modifier.height(12.dp))
                    Text("Downloading… ${(progress * 100).toInt()}%")
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                message?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(onClick = { install() }, enabled = !downloading) {
                Text(if (message != null) "Try again" else "Update now")
            }
        },
        dismissButton = {
            TextButton(
                onClick = { UpdateStartupChecker.dismiss(context, info.latestVersion) },
                enabled = !downloading
            ) {
                Text("Later")
            }
        }
    )
}
