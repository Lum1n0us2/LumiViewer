package io.github.lumi.viewer

import android.os.CancellationSignal
import android.os.Environment
import android.os.OperationCanceledException
import android.os.Process
import android.os.storage.StorageManager
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.StorageVolumeBuilder
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StorageSearchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val root by lazy { tmp.newFolder("internal") }

    @Before fun mount() {
        mountTestVolume(root)
        setAccess(true)
    }

    private fun search(query: String) = searchStorage(app, false, query, false, CancellationSignal())

    @Test fun searchesMountedVolumesIncludingReadOnlyCardsAndKeepsActualPaths() {
        val card = tmp.newFolder("sd")
        val manager = app.getSystemService(StorageManager::class.java)
        shadowOf(manager).addStorageVolume(StorageVolumeBuilder("sd", card, "SD 카드",
            Process.myUserHandle(), Environment.MEDIA_MOUNTED_READ_ONLY)
            .setIsPrimary(false).setIsRemovable(true).setFsUuid("ABCD-1234").build())
        val dir = card.resolve("Books/소설 #1").apply { mkdirs() }
        dir.resolve("여행2.EPUB").createNewFile()
        root.resolve("여행10.txt").createNewFile()
        root.resolve("여행 계획").mkdir()
        val hits = search("여행")
        assertFalse(hits.incomplete)
        assertEquals(listOf("여행 계획", "여행2.EPUB", "여행10.txt"), hits.entries.map { it.name })
        val book = hits.entries[1]
        assertEquals("ABCD-1234", book.uri.authority)
        assertEquals(listOf("SD 카드", "Books", "소설 #1"), hits.parents.getValue(book.uri).map { it.name })
        assertEquals(dir.resolve(book.name), SharedStorage.file(app, book.uri))
        assertEquals(listOf(book), search("books/소설 #1/여행").entries)
    }

    @Test fun skipsPrivatePathsSymlinksAndUnsupportedFiles() {
        for (path in listOf("Android/data", "Android/Obb", "Android/sandbox", ".android_secure", "Android/media")) {
            root.resolve(path).apply { mkdirs() }.resolve("page.png").createNewFile()
        }
        root.resolve("page.mp4").createNewFile()
        Files.createSymbolicLink(root.resolve("loop").toPath(), root.toPath())
        Files.createSymbolicLink(root.resolve("page.pdf").toPath(), tmp.newFile("outside.pdf").toPath())
        assertEquals("/Android/media/page.png", search("PAGE").entries.single().uri.path)
        setAccess(false)
        assertThrows(OpenError::class.java) { search("page") }
    }

    @Test fun cancellingLargeDirectoryScanStopsBetweenFiles() {
        repeat(100) { root.resolve("image$it.webp").createNewFile() }
        val volume = SharedStorage.Volume("primary", "내부 저장소", root)
        val signal = CancellationSignal()
        var seen = 0
        assertThrows(OperationCanceledException::class.java) {
            volume.forEachChild(volume.entry.uri, signal) {
                if (++seen == 4) signal.cancel()
            }
        }
        assertEquals(4, seen)
    }
}
