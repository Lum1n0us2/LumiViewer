package io.github.lumi.viewer

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption

internal object SharedStorage {
    private val mounted = setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)
    private val uuidPattern = Regex("[a-zA-Z0-9-]+")

    fun volumes(context: Context): List<LibraryEntry> = checked {
        mounts(context).map { it.entry }
    }

    fun searchVolumes(context: Context): List<Volume> = checked { mounts(context) }

    fun list(context: Context, folder: Uri): List<LibraryEntry> = checked {
        mount(context, folder).list(folder)
    }

    fun coverImages(context: Context, folder: Uri, signal: CancellationSignal): List<LibraryEntry> = checked {
        signal.throwIfCanceled()
        mount(context, folder).coverImages(folder, signal)
    }

    fun file(context: Context, uri: Uri): File = checked {
        mount(context, uri).file(uri)
    }

    private fun mount(context: Context, uri: Uri) =
        mounts(context).singleOrNull { it.entry.uri.authority == uri.authority } ?: denied()

    @Suppress("DEPRECATION")
    private fun mounts(context: Context): List<Volume> {
        if (!context.hasStorageAccess()) denied()
        val manager = context.getSystemService(StorageManager::class.java) ?: denied()
        val result = mutableListOf<Volume>()
        val available = manager.storageVolumes
        for (volume in available.sortedByDescending { it.isPrimary }) {
            if (volume.state !in mounted) continue
            val id = if (volume.isPrimary) "primary" else
                volume.uuid?.takeIf { it.matches(uuidPattern) && it != "primary" } ?: continue
            val dir = when {
                Build.VERSION.SDK_INT >= 30 -> volume.directory
                volume.isPrimary -> Environment.getExternalStorageDirectory()
                // Android 9 and 10 expose no public path accessor for secondary volumes.
                else -> File("/storage", id).takeIf { manager.getStorageVolume(it)?.uuid == id }
            } ?: continue
            val label = if (volume.isPrimary) "내부 저장소" else volume.getDescription(context)
            if (dir.isDirectory && dir.canRead()) result += Volume(id, label, dir)
        }
        if (available.isEmpty() && Environment.getExternalStorageState() in mounted) {
            val dir = Environment.getExternalStorageDirectory()
            if (dir.isDirectory && dir.canRead()) result += Volume("primary", "내부 저장소", dir)
        }
        if (result.isEmpty()) denied()
        return result
    }

    internal class Volume(id: String, label: String, private val root: File) {
        val entry = LibraryEntry(Uri.Builder().scheme("lumi").authority(id).build(), label, true)

        fun list(uri: Uri): List<LibraryEntry> {
            val entries = mutableListOf<LibraryEntry>()
            forEachChild(uri) { entries.add(it) }
            return sortedEntries(entries, newest = false)
        }

        fun forEachChild(
            uri: Uri,
            signal: CancellationSignal? = null,
            matches: (String) -> Boolean = { true },
            visit: (LibraryEntry) -> Unit
        ) = checked {
            signal?.throwIfCanceled()
            val folder = resolve(uri)
            Files.newDirectoryStream(folder.toPath()).use { stream ->
                for (path in stream) {
                    signal?.throwIfCanceled()
                    val name = path.fileName.toString()
                    // Skip metadata and URI construction for unrelated files during a full scan.
                    if (!matches(name) && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue
                    val child = child(folder, name) ?: continue
                    val directory = child.isDirectory
                    if (!directory && !child.isFile) continue
                    val format = if (directory) null else Document.formatFor(name, null) ?: continue
                    visit(LibraryEntry(
                        uri.buildUpon().appendPath(name).build(), name, directory,
                        if (directory) null else child.length(), child.lastModified().takeIf { it > 0 }, format
                    ))
                }
            }
        }

        fun coverImages(uri: Uri, signal: CancellationSignal): List<LibraryEntry> {
            signal.throwIfCanceled()
            val folder = resolve(uri)
            if (uri.pathSegments.any { it.startsWith('.') }) return emptyList()
            if (!folder.isDirectory) denied()
            val candidates = CoverCandidates()
            Files.newDirectoryStream(folder.toPath()).use { stream ->
                for (path in stream) {
                    signal.throwIfCanceled()
                    val name = path.fileName.toString()
                    val format = Document.formatFor(name, null)
                    if (!candidates.accepts(name, format)) continue
                    if (child(folder, name)?.isFile != true) continue
                    val image = uri.buildUpon().appendPath(name).build()
                    candidates.add(LibraryEntry(image, name, false, format = format))
                }
            }
            signal.throwIfCanceled()
            return candidates.images.mapNotNull { image ->
                signal.throwIfCanceled()
                val file = child(folder, image.name) ?: return@mapNotNull null
                if (file.isFile) image.copy(size = file.length()) else null
            }
        }

        fun file(uri: Uri): File {
            val file = resolve(uri)
            if (!file.isFile || Document.formatFor(file.name, null) == null) denied()
            return file
        }

        private fun resolve(uri: Uri): File {
            if (uri.scheme != "lumi" || uri.authority != entry.uri.authority) denied()
            if (!root.isAbsolute || root.canonicalFile != root || !root.isDirectory || !root.canRead()) denied()
            var file = root
            val expected = entry.uri.buildUpon()
            for (name in uri.pathSegments) {
                expected.appendPath(name)
                file = child(file, name) ?: denied()
            }
            if (uri != expected.build()) denied()
            return file
        }

        private fun child(parent: File, name: String): File? {
            if (name.isEmpty() || name == "." || name == ".." || '/' in name ||
                '\\' in name || '\u0000' in name) return null
            if (parent == root && name.equals(".android_secure", true)) return null
            if (parent.parentFile == root && parent.name.equals("Android", true) &&
                name.lowercase() in privateFolders) return null
            val file = File(parent, name)
            if (Files.isSymbolicLink(file.toPath()) || file.canonicalFile != file || !file.canRead()) return null
            return file
        }
    }

    private val privateFolders = setOf("data", "obb", "sandbox")

    private inline fun <T> checked(block: () -> T): T = try {
        block()
    } catch (_: IOException) {
        denied()
    } catch (_: DirectoryIteratorException) {
        denied()
    } catch (_: SecurityException) {
        denied()
    } catch (_: IllegalArgumentException) {
        denied()
    }

    private fun denied(): Nothing = throw OpenError(R.string.no_access)
}
