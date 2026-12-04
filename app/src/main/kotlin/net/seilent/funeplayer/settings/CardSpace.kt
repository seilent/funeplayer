package net.seilent.funeplayer.settings

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import net.seilent.funeplayer.ui.settings.CardSpace
import java.io.File

private const val STORAGE = "/storage"
private const val MIB = 20

@Suppress("DEPRECATION")
fun volumeRoot(sm: StorageManager, v: StorageVolume): File? = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> v.directory
    v.isPrimary -> Environment.getExternalStorageDirectory()
    else -> v.uuid?.let { File(STORAGE, it) }?.takeIf { f -> sm.getStorageVolume(f)?.let { it.uuid == v.uuid && it.isPrimary == v.isPrimary } == true }
}

fun cardSpace(context: Context, log: (String) -> Unit): CardSpace? {
    val sm = context.getSystemService(StorageManager::class.java)
    val v = sm.storageVolumes.firstOrNull { it.isRemovable && (it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY) } ?: return null
    val root = volumeRoot(sm, v) ?: return null
    return try {
        val s = StatFs(root.path)
        CardSpace(s.availableBytes shr MIB, s.totalBytes shr MIB)
    } catch (e: IllegalArgumentException) {
        log("card: ${e.message}")
        null
    }
}
