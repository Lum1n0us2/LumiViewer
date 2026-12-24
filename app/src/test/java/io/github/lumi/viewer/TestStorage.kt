package io.github.lumi.viewer

import android.app.AppOpsManager
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.StorageVolumeBuilder
import java.io.File

// Environment.isExternalStorageManager() consults the primary volume even without permission.
internal fun mountTestVolume(root: File) {
    ShadowEnvironment.addExternalDir(root.absolutePath)
    ShadowEnvironment.setExternalStorageDirectory(root.toPath())
    ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED)
    val manager = RuntimeEnvironment.getApplication().getSystemService(StorageManager::class.java)
    shadowOf(manager).addStorageVolume(StorageVolumeBuilder("primary", root, "내부 저장소",
        Process.myUserHandle(), Environment.MEDIA_MOUNTED).setIsPrimary(true).build())
}

internal fun setAccess(allowed: Boolean) {
    val app = RuntimeEnvironment.getApplication()
    val ops = shadowOf(app.getSystemService(AppOpsManager::class.java))
    ops.setMode("android:manage_external_storage", app.applicationInfo.uid, app.packageName,
        if (allowed) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_IGNORED)
}
