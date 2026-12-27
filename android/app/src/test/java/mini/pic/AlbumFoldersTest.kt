package mini.pic

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AlbumFoldersTest {
    @get:Rule val storage = TemporaryFolder()

    @Test fun renameHidePublishAndMoveKeepTheWholeFolder() {
        val root = storage.root
        val folders = AlbumFolders(root)
        var album = storage.newFolder("Original")
        File(album, GALLERY_SIGNATURE).writeText("signature")
        File(album, "nested").mkdir()
        File(album, "nested/payload.bin").writeText("payload")
        for (target in listOf(File(root, "Renamed"), File(root, ".Renamed"), File(root, "Renamed"),
            File(folders.pictures, "Renamed"))) {
            assertEquals(AlbumEditResult.DONE, folders.change(album, target))
            assertFalse(album.exists())
            assertTrue(File(target, GALLERY_SIGNATURE).isFile)
            assertEquals("payload", File(target, "nested/payload.bin").readText())
            assertEquals(!target.name.startsWith('.'), target.path in GalleryScanner(root, false).scan())
            album = target
        }
        assertFalse(folders.canMoveToPictures(album))
        assertFalse(folders.canMoveToPictures(folders.pictures))
        assertFalse(folders.canMoveToPictures(File(folders.pictures, "a/b")))
        assertTrue(folders.canMoveToPictures(File(root, "Pictures-extra/a")))
        assertEquals(AlbumEditResult.DONE, folders.change(album, null))
        assertFalse(album.exists())
        assertTrue(folders.pictures.isDirectory)
    }

    @Test fun conflictsAndProtectedPathsDoNotChangeTheFilesystem() {
        val root = storage.root
        val folders = AlbumFolders(root)
        val album = storage.newFolder("Original")
        val destination = storage.newFolder("Existing")
        val photo = File(album, "photo.jpg").apply { writeText("source") }
        val other = File(destination, "photo.jpg").apply { writeText("destination") }
        assertEquals(AlbumEditResult.CONFLICT, folders.change(album, destination))
        assertEquals(AlbumEditResult.FAILED, folders.change(root, null))
        assertEquals(AlbumEditResult.FAILED, folders.change(album, File(album, "child")))
        assertEquals(AlbumEditResult.FAILED, folders.change(album, File(root.parentFile, "outside")))
        assertEquals("source", photo.readText())
        assertEquals("destination", other.readText())
    }

    @Test fun validatesNamesAndRemapsOnlyActualDescendants() {
        for (name in listOf("", " ", ".", "..", "a/b", "a\\b", "a:b", "a\u0000b")) {
            assertFalse(name, validAlbumFolderName(name))
        }
        assertTrue(validAlbumFolderName(".album"))
        val source = File(storage.root, "A").path
        val destination = File(storage.root, "B").path
        val image = File(source, "child/photo.png").path
        val sibling = File(storage.root, "AB/photo.png").path
        assertEquals(File(destination, "child/photo.png").path, relocatedAlbumPath(image, source, destination))
        assertEquals(sibling, relocatedAlbumPath(sibling, source, destination))
        assertNull(relocatedAlbumPath(image, source, null))
    }

    @Test fun protectsSystemAndTopLevelCollectionsWhileAllowingNestedAlbums() {
        val root = storage.root
        val folders = AlbumFolders(root)
        val protectedDirs = listOf(
            File(root, "Android"),
            File(root, "Android/data"),
            File(root, "Android/data/com.example"),
            File(root, "Android/obb"),
            File(root, "DCIM"),
            File(root, "Pictures"),
            File(root, "Download"),
        )
        for (dir in protectedDirs) {
            dir.mkdirs()
            val marker = File(dir, "keep.jpg").apply { writeText("keep") }
            assertFalse("Should protect ${dir.path}", folders.canEdit(dir))
            assertFalse("Should not move ${dir.path}", folders.canMoveToPictures(dir))
            assertEquals(AlbumEditResult.FAILED, folders.change(dir, null))
            assertEquals(AlbumEditResult.FAILED, folders.change(dir, File(root, "Renamed-${dir.name}")))
            assertTrue(marker.isFile)
        }
        val nested = File(root, "Pictures/Trips").apply { mkdirs() }
        val dcimAlbum = File(root, "DCIM/Camera").apply { mkdirs() }
        assertTrue(folders.canEdit(nested))
        assertTrue(folders.canEdit(dcimAlbum))
        assertTrue(folders.canMoveToPictures(dcimAlbum))
    }

    @Test fun symlinksAndUnicodeNamesAreHandledSafely() {
        val root = storage.root
        val folders = AlbumFolders(root)
        val outside = storage.newFolder("outside")
        val sentinel = File(outside, "keep.txt").apply { writeText("keep") }

        val albumLink = File(root, "link-album")
        java.nio.file.Files.createSymbolicLink(albumLink.toPath(), outside.toPath())
        assertEquals(AlbumEditResult.FAILED, folders.change(albumLink, null))
        assertEquals(AlbumEditResult.FAILED, folders.change(albumLink, File(root, "moved-link")))
        assertTrue(sentinel.isFile)

        val realAlbum = File(root, "旅行 2026").apply { mkdirs() }
        val innerLink = File(realAlbum, "external-ref")
        java.nio.file.Files.createSymbolicLink(innerLink.toPath(), outside.toPath())
        val hiddenUnicode = File(root, ".旅行 2026")
        assertEquals(AlbumEditResult.DONE, folders.change(realAlbum, hiddenUnicode))
        assertEquals(AlbumEditResult.DONE, folders.change(hiddenUnicode, null))
        assertFalse(hiddenUnicode.exists())
        assertTrue("External target must not be deleted through symlink", sentinel.isFile)
    }

    @Test fun mediaGroupingOmitsHiddenDirectoriesWhenHiddenAlbumsAreDisabled() {
        val hidden = Pic("/storage/emulated/0/.hidden/child/image.jpg", "/storage/emulated/0/.hidden/child", 1)
        val public = Pic("/storage/emulated/0/Public/image.jpg", "/storage/emulated/0/Public", 2)
        assertEquals(setOf(public.folder), groupGalleryImages(listOf(hidden, public), false).keys)
        assertEquals(setOf(public.folder, hidden.folder), groupGalleryImages(listOf(hidden, public), true).keys)
    }
}
