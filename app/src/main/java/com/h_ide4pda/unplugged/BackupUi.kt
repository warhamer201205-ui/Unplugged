package com.h_ide4pda.unplugged

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private class AndroidPrefs(private val context: Context) : PrefsAccess {
    override fun names(): Set<String> = File(context.dataDir, "shared_prefs").list().orEmpty()
        .filter { it.endsWith(".xml") && !it.startsWith("androidx.") }
        .map { it.removeSuffix(".xml") }.toSet()

    override fun read(name: String): Map<String, Any?> = context.getSharedPreferences(name, 0).all

    override fun replace(name: String, values: Map<String, Any?>): Boolean {
        val edit = context.getSharedPreferences(name, 0).edit().clear()
        values.forEach { (key, value) ->
            when (value) {
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Float -> edit.putFloat(key, value)
                is String -> edit.putString(key, value)
                is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        return edit.commit()
    }
}

private fun exportTo(context: Context, uri: Uri) {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    context.contentResolver.openOutputStream(uri, "wt")!!.use {
        Backup.export(
            it, context.filesDir, AndroidPrefs(context), context.packageName,
            info.versionName.orEmpty(), info.longVersionCode, System.currentTimeMillis(),
        )
    }
}

/** A fresh process: every store and screen then reads the imported data. */
private fun restartApp(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    context.startActivity(Intent.makeRestartActivityTask(intent.component))
    Process.killProcess(Process.myPid())
}

private fun problemText(problem: BackupProblem) = when (problem) {
    BackupProblem.NOT_A_BACKUP -> R.string.backup_bad_file
    BackupProblem.FOREIGN -> R.string.backup_foreign
    BackupProblem.NEWER -> R.string.backup_newer
    BackupProblem.WRITE_FAILED -> R.string.backup_write_failed
}

@Composable
fun BackupBlock() {
    val activity = LocalContext.current
    val context = activity.applicationContext
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<BackupData?>(null) }
    var failure by remember { mutableStateOf<Int?>(null) }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { exportTo(context, uri) }.isSuccess }
            if (ok) Toast.makeText(context, R.string.backup_saved, Toast.LENGTH_SHORT).show()
            else failure = R.string.backup_export_failed
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                pending = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)!!.use { Backup.read(it, context.packageName) }
                }
            } catch (e: BackupException) {
                failure = problemText(e.problem)
            } catch (e: Exception) {
                failure = R.string.backup_bad_file
            }
        }
    }

    Block {
        Title(R.string.backup_title)
        Text(stringResource(R.string.backup_hint))
        Button(onClick = {
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            create.launch("Unplugged-backup-$day.zip")
        }) { Text(stringResource(R.string.backup_export)) }
        OutlinedButton(onClick = { pick.launch(arrayOf("application/zip", "application/octet-stream")) }) {
            Text(stringResource(R.string.backup_import))
        }
    }

    pending?.let { data ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.backup_replace_title)) },
            text = { Text(stringResource(R.string.backup_replace_text)) },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    scope.launch {
                        NotificationService.pause(context)
                        // The service stops on the main thread; wait until it has written its last.
                        var waited = 0
                        while (NotificationService.alive && waited < 100) {
                            delay(50)
                            waited++
                        }
                        try {
                            withContext(Dispatchers.IO) { Backup.apply(data, context.filesDir, AndroidPrefs(context)) }
                            restartApp(activity)
                        } catch (e: BackupException) {
                            failure = problemText(e.problem)
                            NotificationService.sync(context)
                        }
                    }
                }) { Text(stringResource(R.string.backup_replace_ok)) }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    failure?.let { message ->
        AlertDialog(
            onDismissRequest = { failure = null },
            text = { Text(stringResource(message)) },
            confirmButton = { TextButton(onClick = { failure = null }) { Text(stringResource(R.string.ok)) } },
        )
    }
}
