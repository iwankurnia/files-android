package com.iwankurnia.files.feature.browse

import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.NetLoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class BrowseLogicTest {
    private val day = 86_400_000L
    private val now = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 30, 12, 0, 0) }.timeInMillis

    private fun file(name: String, size: Long = 0, modified: Long = now) =
        FileEntry(LocalLoc("/storage/emulated/0/$name"), name, isDir = false, size = size, modified = modified)

    private fun dir(name: String, children: Int = 0, modified: Long = now) =
        FileEntry(LocalLoc("/storage/emulated/0/$name"), name, isDir = true, size = 0, modified = modified, childCount = children)

    private val roots = listOf(Root("/storage/emulated/0", "Phone"), Root("/storage/1234-5678", "SD card"))

    @Test fun naturalOrderPutsSmallNumbersFirstAndIgnoresCase() {
        val sorted = listOf("IMG_10.jpg", "img_2.jpg", "IMG_1.jpg", "a.txt", "B.txt").sortedWith(NaturalOrder)
        assertEquals(listOf("a.txt", "B.txt", "IMG_1.jpg", "img_2.jpg", "IMG_10.jpg"), sorted)
        assertEquals(0, NaturalOrder.compare("same", "same"))
        assert(NaturalOrder.compare("file007", "file7") != 0)
    }

    @Test fun naturalOrderStaysConsistentWithOtherScriptsDigits() {
        // Full-width and Arabic-Indic digits used to count as digits, which made a cycle:
        // "10" < "é" < "١" (by character) but "١" < "10" (one digit against two).
        val names = listOf(
            "10", "é", "١", "9", "a2", "a10", "a١", "a２", "IMG_２.jpg", "IMG_10.jpg",
            "file٣", "file3", "１０", "x", "X1", "x01", "x١٠",
        )
        for (a in names) for (b in names) {
            assertEquals("$a vs $b", Integer.signum(NaturalOrder.compare(a, b)), -Integer.signum(NaturalOrder.compare(b, a)))
            for (c in names) {
                if (NaturalOrder.compare(a, b) <= 0 && NaturalOrder.compare(b, c) <= 0) {
                    assert(NaturalOrder.compare(a, c) <= 0) { "$a <= $b <= $c but $a > $c" }
                }
            }
        }
        assert(NaturalOrder.compare("10", "١") < 0)
        // ASCII numbers still sort as numbers; a long mixed list sorts without breaking TimSort.
        assertEquals(listOf("a2", "a10"), listOf("a10", "a2").sortedWith(NaturalOrder))
        val many = (0 until 400).map { i -> names[i % names.size] + i }.shuffled(java.util.Random(3))
        java.util.Collections.sort(many.toMutableList(), NaturalOrder)
    }

    @Test fun foldersFirstThenByName() {
        val list = listOf(file("b.txt"), dir("Music"), file("a.txt"), dir("Download"))
        assertEquals(listOf("Download", "Music", "a.txt", "b.txt"), sortEntries(list, SortKey.NAME, true, true).map { it.name })
        assertEquals(listOf("Music", "Download", "b.txt", "a.txt"), sortEntries(list, SortKey.NAME, false, true).map { it.name })
        assertEquals(listOf("a.txt", "b.txt", "Download", "Music"), sortEntries(list, SortKey.NAME, true, false).map { it.name })
    }

    @Test fun sizeSortUsesItemCountForFolders() {
        val list = listOf(file("big.mkv", 3_000_000), file("small.txt", 10), dir("Lots", 900), dir("Few", 2))
        assertEquals(listOf("Lots", "Few", "big.mkv", "small.txt"), sortEntries(list, SortKey.SIZE, SortKey.SIZE.defaultAscending, true).map { it.name })
    }

    @Test fun dateSortDefaultsToNewest() {
        val list = listOf(file("old.txt", modified = now - 10 * day), file("new.txt", modified = now), file("mid.txt", modified = now - day))
        assertEquals(listOf("new.txt", "mid.txt", "old.txt"), sortEntries(list, SortKey.DATE, SortKey.DATE.defaultAscending, true).map { it.name })
        assertEquals("Newest", SortKey.DATE.word(SortKey.DATE.defaultAscending))
        assertEquals("Oldest", SortKey.DATE.word(true))
        assertEquals("Largest", SortKey.SIZE.word(false))
        assertEquals("A to Z", SortKey.NAME.word(true))
        assertEquals("Z to A", SortKey.TYPE.word(false))
    }

    @Test fun typeSortGroupsByExtension() {
        val list = listOf(file("b.pdf"), file("a.zip"), file("c.pdf"), file("d.apk"))
        assertEquals(listOf("d.apk", "b.pdf", "c.pdf", "a.zip"), sortEntries(list, SortKey.TYPE, true, true).map { it.name })
    }

    @Test fun rowText() {
        assertEquals("12 items · Today", entryMeta(dir("Docs", 12), now))
        assertEquals("1 item · Yesterday", entryMeta(dir("One", 1, now - day), now))
        assertEquals("412 KB · Today", entryMeta(file("a.pdf", 412_000), now))
        assertEquals("Folder", entryMeta(FileEntry(NetLoc("n", "/x"), "x", true, 0, 0), now))
        assertEquals("212 items", entryShort(dir("Download", 212)))
        assertEquals("3.4 MB", entryShort(file("a.jpg", 3_400_000)))
        assertEquals("3 items · 1.5 MB", folderSummary(listOf(dir("A", 3), file("b", 1_000_000), file("c", 500_000))))
        assertEquals("1 item", folderSummary(listOf(dir("A"))))
    }

    @Test fun ageGroups() {
        assertEquals(AgeGroup.WEEK, ageGroup(now - 3 * day, now))
        assertEquals(AgeGroup.MONTH, ageGroup(now - 20 * day, now))
        assertEquals(AgeGroup.EARLIER, ageGroup(now - 60 * day, now))
        val dec3 = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 3, 12, 0, 0) }.timeInMillis
        // 8 days back from 3 Dec is in November: older than a week and not this month.
        assertEquals(AgeGroup.EARLIER, ageGroup(dec3 - 8 * day, dec3))
        assertEquals(AgeGroup.WEEK, ageGroup(dec3 - 5 * day, dec3))
    }

    @Test fun recentWhenIsFinerToday() {
        assertEquals("Just now", recentWhen(now - 20_000, now))
        assertEquals("2 min ago", recentWhen(now - 125_000, now))
        assertEquals("1 h ago", recentWhen(now - 3_700_000, now))
        assertEquals("Yesterday", recentWhen(now - day, now))
        assertEquals("", recentWhen(0, now))
    }

    @Test fun localCrumbs() {
        val c = crumbsFor("/storage/emulated/0/Download/Telegram", "/storage/emulated/0", "Phone") { LocalLoc(it) }
        assertEquals(listOf("Phone", "Download", "Telegram"), c.map { it.label })
        assertEquals(
            listOf(LocalLoc("/storage/emulated/0"), LocalLoc("/storage/emulated/0/Download"), LocalLoc("/storage/emulated/0/Download/Telegram")),
            c.map { it.loc },
        )
        assertEquals(listOf("Phone"), crumbsFor("/storage/emulated/0", "/storage/emulated/0", "Phone") { LocalLoc(it) }.map { it.label })
    }

    @Test fun networkCrumbsFromShareRoot() {
        val c = crumbsFor("/media/Films", "/", "Home NAS") { NetLoc("nas", it.ifEmpty { "/" }) }
        assertEquals(listOf("Home NAS", "media", "Films"), c.map { it.label })
        assertEquals(listOf(NetLoc("nas", "/"), NetLoc("nas", "/media"), NetLoc("nas", "/media/Films")), c.map { it.loc })
        val sub = crumbsFor("/srv/share/Films", "/srv/share", "Pi") { NetLoc("pi", it) }
        assertEquals(listOf("Pi", "Films"), sub.map { it.label })
        val outside = crumbsFor("/etc/x", "/srv/share", "Pi") { NetLoc("pi", it) }
        assertEquals(listOf("x"), outside.map { it.label })
    }

    @Test fun trailsAndParents() {
        assertEquals("Phone › Download", folderTrail("/storage/emulated/0/Download", roots))
        assertEquals("Phone", folderTrail("/storage/emulated/0", roots))
        assertEquals("Phone › … › Scans › 2026", folderTrail("/storage/emulated/0/Pictures/Scans/2026", roots))
        assertEquals("SD card › Work", folderTrail("/storage/1234-5678/Work", roots))
        assertEquals("Documents › Work", folderInside("/storage/emulated/0/Documents/Work", roots))
        assertEquals("Phone", folderInside("/storage/emulated/0", roots))
        assertEquals("Camera", parentLabel("/storage/emulated/0/DCIM/Camera/IMG_1.jpg", roots))
        assertEquals("Phone", parentLabel("/storage/emulated/0/notes.txt", roots))
        assertEquals("SD card", parentLabel("/storage/1234-5678/a.txt", roots))
        // A sibling whose name starts with the root's name is not inside it.
        assertNull(rootOf("/storage/emulated/01/x", roots))
        assertEquals("Home NAS › Paperwork", folderTrail("/Paperwork", listOf(Root("/", "Home NAS"))))
    }

    @Test fun smallFormats() {
        assertEquals("422 KB (421,884 bytes)", exactSize(421_884))
        assertEquals("1 B (1 byte)", exactSize(1))
        assertEquals("9f2c 41e0 7ab3", groupHex("9F2C41E07AB3"))
        assertEquals("", joinWithAnd(emptyList()))
        assertEquals("phone", joinWithAnd(listOf("phone")))
        assertEquals("phone and USB", joinWithAnd(listOf("phone", "USB")))
        assertEquals("phone, SD card and USB", joinWithAnd(listOf("phone", "SD card", "USB")))
    }
}
