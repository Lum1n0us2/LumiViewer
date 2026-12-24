package io.github.lumi.viewer

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast

internal fun Context.hasStorageAccess(): Boolean = if (Build.VERSION.SDK_INT >= 30) {
    Environment.isExternalStorageManager()
} else {
    checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
}

internal const val STORAGE_REQUEST = 21

internal fun Activity.requestStorageAccess() {
    val packageUri = Uri.fromParts("package", packageName, null)
    val read = Manifest.permission.READ_EXTERNAL_STORAGE
    val screens = when {
        Build.VERSION.SDK_INT >= 30 -> listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        )
        settings.getBoolean("readRequested", false) && !shouldShowRequestPermissionRationale(read) ->
            listOf(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
        else -> {
            settings.edit().putBoolean("readRequested", true).apply()
            requestPermissions(arrayOf(read), STORAGE_REQUEST)
            return
        }
    }
    for (screen in screens) {
        try {
            startActivity(screen)
            return
        } catch (_: ActivityNotFoundException) {
            continue
        } catch (_: SecurityException) {
            continue
        }
    }
    Toast.makeText(this, R.string.storage_settings_missing, Toast.LENGTH_LONG).show()
}
