package com.iwankurnia.files.feature.browse.ops

import com.iwankurnia.files.core.data.FileRandomReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import kotlin.random.Random

class OpsTextTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun keepBothNames() {
        assertEquals("a (1).txt", NameRules.keepBothName("a.txt", false, setOf("a.txt")))
        assertEquals("a (2).txt", NameRules.keepBothName("a.txt", false, setOf("a.txt", "a (1).txt")))
        assertEquals("archive (1).tar.gz", NameRules.keepBothName("archive.tar.gz", false, setOf("archive.tar.gz")))
        assertEquals("a (2).txt", NameRules.keepBothName("a (1).txt", false, setOf("a (1).txt")))
        assertEquals(".bashrc (1)", NameRules.keepBothName(".bashrc", false, setOf(".bashrc")))
        assertEquals("notes (1)", NameRules.keepBothName("notes", false, setOf("notes")))
        // Folders keep dots in their names.
        assertEquals("Photos 2024.backup (1)", NameRules.keepBothName("Photos 2024.backup", true, setOf("Photos 2024.backup")))
        // A year in brackets is not a counter.
        assertEquals("Report (2024) (1).pdf", NameRules.keepBothName("Report (2024).pdf", false, setOf("Report (2024).pdf")))
        // Phone storage ignores case.
        assertEquals("A (1).TXT", NameRules.keepBothName("A.TXT", false, setOf("a.txt")))
    }

    @Test fun splitsAndSelection() {
        assertEquals("archive" to ".tar.gz", NameRules.splitExtension("archive.tar.gz"))
        assertEquals("a" to ".txt", NameRules.splitExtension("a.txt"))
        assertEquals(".bashrc" to "", NameRules.splitExtension(".bashrc"))
        assertEquals("ends." to "", NameRules.splitExtension("ends."))
        assertEquals(7, NameRules.selectionEnd("Invoice.pdf", isDir = false))
        assertEquals(10, NameRules.selectionEnd("Photos.old", isDir = true))
    }

    @Test fun nameValidation() {
        assertNotNull(NameRules.problem(""))
        assertNotNull(NameRules.problem("   "))
        assertNotNull(NameRules.problem("a/b"))
        assertNotNull(NameRules.problem("."))
        assertNotNull(NameRules.problem(".."))
        assertNotNull(NameRules.problem("x".repeat(256)))
        assertNull(NameRules.problem("Holiday 2026.jpg"))
        assertNull(NameRules.problem(".nomedia"))
        assertNull(NameRules.problem("..hidden"))
    }

    @Test fun trashedPrefixIsStripped() {
        assertEquals("IMG_1650.jpg", NameRules.stripTrashedPrefix(".trashed-1767225600-IMG_1650.jpg"))
        assertEquals("a-b.txt", NameRules.stripTrashedPrefix(".trashed-1-a-b.txt"))
        assertEquals("plain.txt", NameRules.stripTrashedPrefix("plain.txt"))
        assertEquals(".trashed-notanumber-x", NameRules.stripTrashedPrefix(".trashed-notanumber-x"))
    }

    @Test fun titles() {
        assertEquals("Copying 3 items to Documents", OpTitles.of(move = false, count = 3, singleName = null, dest = "Documents"))
        assertEquals("Moving Wedding 2024.mp4 to phone", OpTitles.of(move = true, count = 1, singleName = "Wedding 2024.mp4", dest = "phone"))
        assertEquals("Copied 3 items to Documents", OpTitles.of(false, 3, null, "Documents", finished = true))
        assertEquals("Moved 2 items to Home NAS", OpTitles.of(true, 2, null, "Home NAS", finished = true))
    }

    @Test fun progressLine() {
        val total = 12_100_000_000L
        val done = 4_600_000_000L
        val bps = 21_000_000L
        assertEquals("4.6 of 12.1 GB · 21 MB/s · about 6 min left", ProgressText.line(done, total, bps))
        assertEquals("4.6 of 12.1 GB", ProgressText.line(done, total, 0))
        assertEquals("Getting ready…", ProgressText.line(0, 0, 0))
        assertEquals("300 of 900 KB", ProgressText.amounts(300_000, 900_000))
        assertEquals("1.5 of 2.0 MB", ProgressText.amounts(1_500_000, 2_000_000))
        assertEquals("4.2 MB/s", ProgressText.speed(4_200_000))
        assertEquals("640 KB/s", ProgressText.speed(640_000))
    }

    @Test fun etaWording() {
        assertEquals("less than a minute left", ProgressText.eta(10_000_000, 1_000_000))
        assertEquals("about 2 min left", ProgressText.eta(61_000_000, 1_000_000))
        assertEquals("about 1 h 20 min left", ProgressText.eta(4_800_000_000, 1_000_000))
        assertEquals("about 2 h left", ProgressText.eta(7_200_000_000, 1_000_000))
        assertNull(ProgressText.eta(100, 0))
    }

    @Test fun speedIsSmoothed() {
        var now = 0L
        val m = SpeedMeter(clock = { now })
        assertEquals(0, m.sample(0))
        now = 1_000
        assertEquals(10_000_000, m.sample(10_000_000))
        // Too soon for a new sample: the last value stays.
        now = 1_100
        assertEquals(10_000_000, m.sample(10_500_000))
        // A burst to 30 MB/s moves the average only part of the way.
        now = 2_000
        val s = m.sample(40_000_000)
        assertTrue(s in 10_000_001..29_999_999)
    }

    @Test fun trashWording() {
        val day = 24L * 60 * 60 * 1000
        assertEquals(0, TrashText.daysLeft(1000, 2000))
        assertEquals(1, TrashText.daysLeft(day / 2, 0))
        assertEquals(3, TrashText.daysLeft(3 * day, 0))
        assertEquals("Goes today", TrashText.chip(0))
        assertEquals("1 day left", TrashText.chip(1))
        assertEquals("19 days left", TrashText.chip(19))
        assertTrue(TrashText.soon(3))
        assertFalse(TrashText.soon(4))
        assertEquals("Going this week", TrashText.group(7))
        assertEquals("Later", TrashText.group(8))
    }

    @Test fun streamsCompareByteByByte() {
        val a = Random(1).nextBytes(300_000)
        val b = a.copyOf()
        assertTrue(ContentCompare.sameStreams(ByteArrayInputStream(a), ByteArrayInputStream(b)))
        b[299_999] = (b[299_999] + 1).toByte()
        assertFalse(ContentCompare.sameStreams(ByteArrayInputStream(a), ByteArrayInputStream(b)))
        assertFalse(ContentCompare.sameStreams(ByteArrayInputStream(a), ByteArrayInputStream(a.copyOf(200_000))))
        assertTrue(ContentCompare.sameStreams(ByteArrayInputStream(ByteArray(0)), ByteArrayInputStream(ByteArray(0))))
    }

    @Test fun endsCompareForNetworkFiles() {
        val data = Random(2).nextBytes(3 * 1024 * 1024)
        val fa = tmp.newFile("a.bin").apply { writeBytes(data) }
        val fb = tmp.newFile("b.bin").apply { writeBytes(data) }
        // A difference in the middle is outside the windows: the quick check can't see it (callers say so).
        val middle = data.copyOf().also { it[1_500_000] = (it[1_500_000] + 1).toByte() }
        val fc = tmp.newFile("c.bin").apply { writeBytes(middle) }
        val tail = data.copyOf().also { it[it.size - 10] = (it[it.size - 10] + 1).toByte() }
        val fd = tmp.newFile("d.bin").apply { writeBytes(tail) }
        FileRandomReader(fa).use { ra ->
            FileRandomReader(fb).use { rb -> assertTrue(ContentCompare.sameEnds(ra, rb)) }
            FileRandomReader(fc).use { rc -> assertTrue(ContentCompare.sameEnds(ra, rc)) }
            FileRandomReader(fd).use { rd -> assertFalse(ContentCompare.sameEnds(ra, rd)) }
        }
        val small = tmp.newFile("s.bin").apply { writeBytes(data.copyOf(1000)) }
        val small2 = tmp.newFile("s2.bin").apply { writeBytes(data.copyOf(1000).also { it[500] = 0x7f }) }
        FileRandomReader(small).use { a -> FileRandomReader(small2).use { b -> assertEquals(data[500] == 0x7f.toByte(), ContentCompare.sameEnds(a, b)) } }
    }

    @Test fun friendlyReasons() {
        assertEquals("there isn't enough space. Free some up and try again.", CopyEngine.friendlyReason(java.io.IOException("write failed: ENOSPC (No space left on device)")))
        assertEquals("Android didn't allow it there.", CopyEngine.friendlyReason(java.io.FileNotFoundException("/x: open failed: EACCES (Permission denied)")))
        assertEquals("Couldn't delete x.", CopyEngine.friendlyReason(java.io.IOException("Couldn't delete x.")))
    }
}
