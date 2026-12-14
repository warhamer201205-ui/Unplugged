package com.h_ide4pda.unplugged

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

private const val PROFILE_URL = "https://4pda.to/forum/index.php?showuser=4077878"
private const val SOURCE_URL = "https://github.com/H-IDE4PDA/Unplugged"

/** The browser opens the page; the app itself has no internet permission. */
private fun openPage(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: Exception) {
        Toast.makeText(context, url, Toast.LENGTH_LONG).show()
    }
}

@Composable
fun AboutBlock() {
    val context = LocalContext.current
    val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    Block {
        Title(R.string.about_title)
        Text(stringResource(R.string.about_version, version))
        Text(stringResource(R.string.about_free))
        Text(stringResource(R.string.about_no_internet))
        TextButton(onClick = { openPage(context, PROFILE_URL) }) { Text(stringResource(R.string.about_4pda)) }
        TextButton(onClick = { openPage(context, SOURCE_URL) }) { Text(stringResource(R.string.about_github)) }
    }
}
