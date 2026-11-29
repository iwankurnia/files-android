package com.iwankurnia.files.feature.browse.ops

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Empty-folder removal: one empty folder at a time, deepest first, never a file. */
class EmptyTreesTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var root: File

    @Before fun setUp() {
        root = tmp.newFolder("storage")
    }

    @Test fun aTreeOfEmptyFoldersGoes() {
        File(root, "a/b/c").mkdirs()
        File(root, "a/d").mkdirs()
        assertTrue(EmptyTrees.remove(File(root, "a")))
        assertFalse(File(root, "a").exists())
    }

    @Test fun aFolderThatIsAlreadyGoneCountsAsRemoved() {
        assertTrue(EmptyTrees.remove(File(root, "never-there")))
    }

    @Test fun anythingInsideKeepsTheWholeFolderUntouched() {
        File(root, "a/b").mkdirs()
        File(root, "a/empty").mkdirs()
        File(root, "a/b/photo.jpg").writeText("x")
        File(root, "h/.thumbnails").mkdirs()
        assertFalse(EmptyTrees.remove(File(root, "a")))
        assertFalse(EmptyTrees.remove(File(root, "h")))
        assertTrue(File(root, "a/b/photo.jpg").exists())
        assertTrue(File(root, "a/empty").isDirectory)
        assertTrue(File(root, "h/.thumbnails").isDirectory)
    }

    @Test fun aFileThatArrivesAfterTheCheckIsNeverDeleted() {
        // As if a sync app wrote a file between the check and the delete: the deletes themselves
        // must refuse, folder by folder, instead of removing everything below.
        File(root, "a/b/c").mkdirs()
        File(root, "a/side").mkdirs()
        File(root, "a/b/new.txt").writeText("arrived just now")
        assertFalse(EmptyTrees.removeDeepestFirst(File(root, "a")))
        assertTrue(File(root, "a/b/new.txt").exists())
        // The empty folders around it went; the ones holding it stayed.
        assertFalse(File(root, "a/b/c").exists())
        assertFalse(File(root, "a/side").exists())
        assertTrue(File(root, "a/b").isDirectory)
        assertTrue(File(root, "a").isDirectory)
    }
}
