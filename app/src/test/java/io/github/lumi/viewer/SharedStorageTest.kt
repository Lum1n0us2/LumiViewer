package io.github.lumi.viewer

import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharedStorageTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root by lazy { tmp.newFolder("root") }
    private val volume by lazy { SharedStorage.Volume("primary", "내부 저장소", root) }

    @Test fun listsOneLevelWithFolderFirstAndRoundTripsEncodedNames() {
        val nested = File(root, "만화 #1 + 50%").apply { mkdir() }
        val page = File(nested, "그림?.PNG").apply { writeText("page") }
        listOf("10.jpg", "2.txt", "movie.mp4", "no-extension").forEach { File(root, it).createNewFile() }
        val children = volume.list(volume.entry.uri)
        assertEquals(listOf(nested.name, "2.txt", "10.jpg"), children.map { it.name })
        val entry = volume.list(children.first().uri).single()
        assertEquals("png", entry.format)
        assertEquals(4L, entry.size)
        assertEquals(page, volume.file(Uri.parse(entry.uri.toString())))
        assertThrows(OpenError::class.java) { volume.file(children.first().uri) }
        assertThrows(OpenError::class.java) { volume.file(Uri.parse("lumi://primary/movie.mp4")) }
    }

    @Test fun usesTheVolumeIdAfterRemount() {
        val first = SharedStorage.Volume("1234-ABCD", "SD", root)
        File(root, "1.pdf").createNewFile()
        val uri = first.list(first.entry.uri).single().uri
        val other = tmp.newFolder("new-mount")
        val moved = File(other, "1.pdf").apply { createNewFile() }
        val second = SharedStorage.Volume("1234-ABCD", "SD", other)
        assertEquals(moved, second.file(uri))
        assertThrows(OpenError::class.java) { volume.file(uri) }
    }

    @Test fun coverCandidatesAreTheFirstFourDirectImagesInNaturalOrder() {
        val folder = File(root, "책 1 #").apply { mkdir() }
        val uri = volume.entry.uri.buildUpon().appendPath(folder.name).build()
        val nested = File(folder, "0.png").apply { mkdir() }
        File(nested, "1.jpg").createNewFile()
        for (name in listOf("99.jpg", "11.PNG", "10.jpg", "3.WeBp", "2.GIF", "1.jpeg", ".1.jpg", "0.pdf")) {
            File(folder, name).writeText("page")
        }
        Files.createSymbolicLink(File(folder, "0.jpg").toPath(), File(folder, "2.GIF").toPath())
        val covers = volume.coverImages(uri, CancellationSignal())
        assertEquals(listOf("1.jpeg", "2.GIF", "3.WeBp", "10.jpg"), covers.map { it.name })
        assertEquals(listOf("jpeg", "gif", "webp", "jpg"), covers.map { it.format })
        assertEquals(listOf(4L, 4L, 4L, 4L), covers.map { it.size })
        for (image in covers) assertEquals(File(folder, image.name), volume.file(image.uri))
    }

    @Test fun coversNeverDescendOrReadHiddenFoldersAndRejectSymlinkFolders() {
        val hidden = File(root, ".private").apply { mkdir() }
        File(hidden, "1.png").createNewFile()
        val other = File(root, "nested").apply { mkdir() }
        File(other, "1.jpg").createNewFile()
        Files.createSymbolicLink(File(root, "link").toPath(), other.toPath())
        val signal = CancellationSignal()
        assertEquals(emptyList<LibraryEntry>(), volume.coverImages(volume.entry.uri, signal))
        assertEquals(emptyList<LibraryEntry>(), volume.coverImages(Uri.parse("lumi://primary/.private"), signal))
        assertThrows(OpenError::class.java) { volume.coverImages(Uri.parse("lumi://primary/link"), signal) }
        assertThrows(OpenError::class.java) { volume.coverImages(Uri.parse("lumi://primary/.."), signal) }
    }

    @Test fun canceledCoverRequestStopsBeforeReadingTheFolder() {
        val signal = CancellationSignal().apply { cancel() }
        assertThrows(OperationCanceledException::class.java) {
            volume.coverImages(Uri.parse("lumi://primary/missing"), signal)
        }
    }

    @Test fun rejectsSiblingEscapesAliasesAndSymlinksEvenWhenTheirTargetIsInside() {
        val outside = tmp.newFile("outside.txt")
        val inside = File(root, "inside.txt").apply { createNewFile() }
        Files.createSymbolicLink(File(root, "out.txt").toPath(), outside.toPath())
        Files.createSymbolicLink(File(root, "in.txt").toPath(), inside.toPath())
        val sibling = tmp.newFolder("root-other")
        File(sibling, "outside.txt").createNewFile()
        Files.createSymbolicLink(File(root, "link").toPath(), sibling.toPath())
        assertEquals(listOf("inside.txt"), volume.list(volume.entry.uri).map { it.name })
        for (path in listOf(
            "../outside.txt", "%2E%2E/outside.txt", "..%2Foutside.txt", "/inside.txt",
            "link/outside.txt", "in.txt", "out.txt", "inside.txt?extra=1", "inside.txt#part"
        )) {
            assertThrows(path, OpenError::class.java) { volume.file(Uri.parse("lumi://primary/$path")) }
        }
    }

    @Test fun excludesPrivateDirectoriesFromListingsAndDirectOpening() {
        val android = File(root, "Android").apply { mkdir() }
        for (name in listOf("data", "OBB", "sandbox", "media")) {
            val folder = File(android, name).apply { mkdir() }
            File(folder, "1.jpg").createNewFile()
            if (name != "media") {
                assertThrows(OpenError::class.java) {
                    volume.file(Uri.parse("lumi://primary/Android/$name/1.jpg"))
                }
            }
        }
        assertEquals(listOf("media"), volume.list(Uri.parse("lumi://primary/Android")).map { it.name })
    }
}
