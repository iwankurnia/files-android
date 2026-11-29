package com.iwankurnia.files.feature.clean

import com.iwankurnia.files.feature.clean.data.ApkRule
import com.iwankurnia.files.feature.clean.data.CleanRule
import com.iwankurnia.files.feature.clean.data.CleanSummary
import com.iwankurnia.files.feature.clean.data.CleanText
import com.iwankurnia.files.feature.clean.data.DupGroup
import com.iwankurnia.files.feature.clean.data.EmptyFolders
import com.iwankurnia.files.feature.clean.data.FoundFile
import com.iwankurnia.files.feature.clean.data.PathLabels
import com.iwankurnia.files.feature.clean.data.RootLabel
import com.iwankurnia.files.feature.clean.data.RuleChecks
import com.iwankurnia.files.feature.clean.data.RuleEngine
import com.iwankurnia.files.feature.clean.data.RuleState
import com.iwankurnia.files.feature.clean.data.StorageSplit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The plain rules: thresholds, folders, APK versions, empty folders and every number format. */
class CleanRulesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val phone = "/storage/emulated/0"
    private val sd = "/storage/1A2B-3C4D"
    private val roots = listOf(phone, sd)
    private val day = RuleChecks.DAY_MS
    private val now = 1_800_000_000_000L

    // ---- thresholds ---------------------------------------------------------------------------

    @Test fun largeMeansStrictlyBiggerInDecimalMegabytes() {
        assertTrue(RuleChecks.isLarge(500_000_001, 500))
        assertFalse(RuleChecks.isLarge(500_000_000, 500))
        assertFalse(RuleChecks.isLarge(524_288_000 - 25_000_000, 500)) // 475 MB
        assertTrue(RuleChecks.isLarge(1_000_000_001, 1000))
        assertFalse(RuleChecks.isLarge(999_999_999, 1000))
    }

    @Test fun olderThanCountsWholeDaysAndNeverUnknownDates() {
        assertTrue(RuleChecks.olderThan(now - 91 * day, 90, now))
        assertTrue(RuleChecks.olderThan(now - 90 * day - 1, 90, now))
        assertFalse(RuleChecks.olderThan(now - 90 * day, 90, now))
        assertFalse(RuleChecks.olderThan(now - 89 * day, 90, now))
        assertFalse(RuleChecks.olderThan(0, 90, now))
    }

    @Test fun lastUseIsTheLaterOfModifiedAndAccessed() {
        assertEquals(500L, RuleChecks.lastUse(500, null))
        assertEquals(900L, RuleChecks.lastUse(500, 900))
        assertEquals(500L, RuleChecks.lastUse(500, 100))
    }

    @Test fun largeRuleListsBiggestFirst() {
        val files = listOf(f("$phone/a", 600_000_000), f("$phone/b", 100), f("$sd/c", 2_000_000_000), f("$phone/d", 500_000_000))
        assertEquals(listOf("$sd/c", "$phone/a"), RuleEngine.large(files, 500).map { it.path })
        assertEquals(listOf("$sd/c"), RuleEngine.large(files, 1000).map { it.path })
    }

    // ---- folders ------------------------------------------------------------------------------

    @Test fun downloadMeansTheDownloadFolderOnAnyDriveAtAnyDepth() {
        assertTrue(RuleChecks.isInDownload("$phone/Download/x.pdf", roots))
        assertTrue(RuleChecks.isInDownload("$phone/Download/Telegram/x.pdf", roots))
        assertTrue(RuleChecks.isInDownload("$sd/Download/x.pdf", roots))
        assertTrue(RuleChecks.isInDownload("$phone/download/x.pdf", roots))
        assertFalse(RuleChecks.isInDownload("$phone/Downloads/x.pdf", roots))
        assertFalse(RuleChecks.isInDownload("$phone/Documents/Download/x.pdf", roots))
        assertFalse(RuleChecks.isInDownload("$phone/Download", roots))
        assertFalse(RuleChecks.isInDownload("/somewhere/Download/x.pdf", roots))
    }

    @Test fun screenshotsMeansPicturesOrDcimScreenshots() {
        assertTrue(RuleChecks.isInScreenshots("$phone/Pictures/Screenshots/s.png", roots))
        assertTrue(RuleChecks.isInScreenshots("$phone/DCIM/Screenshots/s.png", roots))
        assertTrue(RuleChecks.isInScreenshots("$phone/DCIM/Screenshots/2026/s.png", roots))
        assertTrue(RuleChecks.isInScreenshots("$sd/pictures/screenshots/s.png", roots))
        assertFalse(RuleChecks.isInScreenshots("$phone/DCIM/Camera/s.jpg", roots))
        assertFalse(RuleChecks.isInScreenshots("$phone/Screenshots/s.png", roots))
        assertFalse(RuleChecks.isInScreenshots("$phone/Download/Pictures/Screenshots/s.png", roots))
        assertFalse(RuleChecks.isInScreenshots("$phone/Pictures/Screenshots", roots))
    }

    @Test fun oldScreenshotsAreOlderThanSixtyDaysOldestFirst() {
        val files = listOf(
            f("$phone/Pictures/Screenshots/new.png", 1, now - 10 * day),
            f("$phone/Pictures/Screenshots/old.png", 1, now - 61 * day),
            f("$phone/DCIM/Screenshots/older.png", 1, now - 200 * day),
            f("$phone/DCIM/Camera/old.jpg", 1, now - 300 * day),
            f("$phone/Pictures/Screenshots/edge.png", 1, now - 60 * day),
        )
        assertEquals(listOf("older.png", "old.png"), RuleEngine.oldScreenshots(files, roots, now).map { it.name })
    }

    @Test fun oldDownloadsUseTheLastTouchAndTheSetting() {
        val files = listOf(
            f("$phone/Download/old.zip", 1, now - 100 * day),
            f("$phone/Download/opened.zip", 1, now - 100 * day),
            f("$phone/Download/recent.zip", 1, now - 10 * day),
            f("$phone/Documents/old.pdf", 1, now - 400 * day),
            f("$sd/Download/ancient.iso", 1, now - 400 * day),
        )
        val accessed = mapOf("$phone/Download/opened.zip" to now - 5 * day)
        val old90 = RuleEngine.oldDownloads(files, roots, 90, now) { RuleChecks.lastUse(it.modified, accessed[it.path]) }
        assertEquals(listOf("ancient.iso", "old.zip"), old90.map { it.name })
        assertEquals(listOf("ancient.iso"), RuleEngine.oldDownloads(files, roots, 180, now).map { it.name })
        assertEquals(4, RuleEngine.oldDownloads(files, roots, 1, now).size)
    }

    // ---- APKs ---------------------------------------------------------------------------------

    @Test fun anApkIsUsedWhenTheSameOrANewerVersionIsInstalled() {
        assertTrue(ApkRule.isUsed(installedVersion = 10, apkVersion = 10))
        assertTrue(ApkRule.isUsed(installedVersion = 11, apkVersion = 10))
        assertFalse(ApkRule.isUsed(installedVersion = 9, apkVersion = 10))
        assertFalse(ApkRule.isUsed(installedVersion = null, apkVersion = 10))
        assertFalse(ApkRule.isUsed(installedVersion = 10, apkVersion = null))
    }

    @Test fun onlyPlainApksAreRead() {
        val files = listOf(f("$phone/Download/a.apk", 1), f("$phone/Download/b.APK", 1), f("$phone/Download/c.apks", 1), f("$phone/Download/d.xapk", 1))
        assertEquals(listOf("a.apk", "b.APK"), RuleEngine.apks(files).map { it.name })
    }

    // ---- empty folders ------------------------------------------------------------------------

    @Test fun emptyFoldersNestedDeepestFirstAndHiddenFilesCount() = runBlocking {
        val root = tmp.newFolder("vol")
        File(root, "a").mkdirs() // empty
        File(root, "b/c/d").mkdirs() // b, c and d are all empty
        File(root, "e").mkdirs(); File(root, "e/.nomedia").writeText("") // a hidden file is something
        File(root, "f/.git").mkdirs() // so is a hidden folder
        File(root, "g/h").mkdirs(); File(root, "g/file.txt").writeText("x") // g has a file, h is empty
        File(root, "top.txt").writeText("x")
        val found = EmptyFolders.find(root).map { it.path.removePrefix(root.path + "/") }
        assertEquals(listOf("b/c/d", "b/c", "g/h", "a", "b"), found)
        assertTrue(EmptyFolders.find(root).all { it.isDir && it.size == 0L })
    }

    @Test fun keptAndSkippedFoldersAreNotListed() = runBlocking {
        val root = tmp.newFolder("vol2")
        File(root, "Music").mkdirs() // Android's own: not listed
        File(root, "Pictures/Old").mkdirs() // Old is listed, Pictures is not
        File(root, "Android/data").mkdirs() // never looked into, so neither counts
        val found = EmptyFolders.find(
            root,
            skip = { dir, depth -> depth == 1 && dir.name == "Android" },
            keep = { dir, depth -> depth == 1 && dir.name in setOf("Music", "Pictures") },
        ).map { it.path.removePrefix(root.path + "/") }
        assertEquals(listOf("Pictures/Old"), found)
    }

    @Test fun emptyTreeIsCheckedAgainBeforeRemoving() {
        val root = tmp.newFolder("vol3")
        val b = File(root, "b").also { File(it, "c").mkdirs() }
        assertTrue(EmptyFolders.isEmptyTree(b))
        File(b, "c/.hidden").writeText("")
        assertFalse(EmptyFolders.isEmptyTree(b))
        assertFalse(EmptyFolders.isEmptyTree(File(root, "missing")))
    }

    // ---- labels -------------------------------------------------------------------------------

    private val labels = listOf(RootLabel(phone, "Phone", internal = true), RootLabel(sd, "SD card", internal = false))

    @Test fun folderLabelsReadLikeTheDesign() {
        assertEquals("Movies › Family", PathLabels.folderOf("$phone/Movies/Family/w.mp4", labels))
        assertEquals("Download", PathLabels.folderOf("$phone/Download/a.zip", labels))
        assertEquals("Phone", PathLabels.folderOf("$phone/a.zip", labels))
        assertEquals("… › Bali › Day 2", PathLabels.folderOf("$phone/Pictures/Trips/Bali/Day 2/x.jpg", labels))
        assertEquals("SD card › Download", PathLabels.folderOf("$sd/Download/a.zip", labels))
        assertEquals("SD card", PathLabels.folderOf("$sd/a.zip", labels))
        assertEquals("Phone", PathLabels.folderOf("$phone/Empty", labels))
    }

    // ---- text and the summary -----------------------------------------------------------------

    @Test fun limitsAndExplanations() {
        assertEquals("100 MB", CleanText.limitLabel(100))
        assertEquals("500 MB", CleanText.limitLabel(500))
        assertEquals("1 GB", CleanText.limitLabel(1000))
        assertEquals("Bigger than 500 MB", CleanText.explanation(CleanRule.LARGE, 500, 90))
        assertEquals("Bigger than 1 GB", CleanText.explanation(CleanRule.LARGE, 1000, 90))
        assertEquals("In Download and not changed for 90 days", CleanText.explanation(CleanRule.OLD_DOWNLOADS, 500, 90))
        assertEquals("In Download and not changed for 30 days", CleanText.explanation(CleanRule.OLD_DOWNLOADS, 500, 30))
        assertEquals("Older than 60 days", CleanText.explanation(CleanRule.OLD_SCREENSHOTS, 500, 90))
        assertEquals("APKs for apps that are already installed", CleanText.explanation(CleanRule.USED_APKS, 500, 90))
        assertEquals("Nothing inside, not even hidden files", CleanText.explanation(CleanRule.EMPTY_FOLDERS, 500, 90))
        assertEquals("Already deleted, waiting out 30 days", CleanText.explanation(CleanRule.TRASH, 500, 90))
    }

    @Test fun rowAmounts() {
        assertEquals("2.4 GB" to "186 files", CleanText.amount(CleanRule.DUPLICATES, 2_400_000_000, 186))
        assertEquals("412.0 MB" to "6 files", CleanText.amount(CleanRule.USED_APKS, 412_000_000, 6))
        assertEquals("1.2 MB" to "1 file", CleanText.amount(CleanRule.LARGE, 1_200_000, 1))
        assertEquals("23" to "folders", CleanText.amount(CleanRule.EMPTY_FOLDERS, 0, 23))
        assertEquals("1" to "folder", CleanText.amount(CleanRule.EMPTY_FOLDERS, 0, 1))
        assertEquals("1,204" to "folders", CleanText.amount(CleanRule.EMPTY_FOLDERS, 0, 1204))
        assertEquals("None" to "", CleanText.amount(CleanRule.TRASH, 0, 0))
    }

    @Test fun bottomActionsAndToasts() {
        assertEquals("Move 4 to Trash · 1.3 GB", CleanText.clearAction(4, 1_300_000_000, useTrash = true))
        assertEquals("Delete 4 for good · 1.3 GB", CleanText.clearAction(4, 1_300_000_000, useTrash = false))
        assertEquals("Remove 3 empty folders", CleanText.clearAction(3, 0, useTrash = true, folders = true))
        assertEquals("Remove 1 empty folder", CleanText.clearAction(1, 0, useTrash = false, folders = true))
        assertEquals("Nothing selected", CleanText.clearAction(0, 0, useTrash = true))
        assertEquals("Nothing marked", CleanText.clearAction(0, 0, useTrash = true, none = "Nothing marked"))
        assertEquals("Moved 1 file to Trash.", CleanText.cleared(1, toTrash = true, folders = false))
        assertEquals("Deleted 12 files for good.", CleanText.cleared(12, toTrash = false, folders = false))
        assertEquals("12.1 GB × 3", CleanText.groupMeta(12_100_000_000, 3))
    }

    @Test fun couldFreeCountsEachFileOnceAndAddsTheTrash() {
        val big = f("$phone/Download/big.iso", 2_000_000_000, now - 400 * day)
        val dupKept = f("$phone/Movies/w.mp4", 1_000_000_000, 1)
        val dupCopy = f("$phone/Download/w.mp4", 1_000_000_000, 2)
        val rules = mapOf(
            CleanRule.DUPLICATES to RuleState.ofGroups(listOf(DupGroup("k", 1_000_000_000, listOf(dupKept, dupCopy)))),
            CleanRule.LARGE to RuleState.ofFiles(listOf(big, dupKept, dupCopy)),
            CleanRule.OLD_DOWNLOADS to RuleState.ofFiles(listOf(big)),
            CleanRule.EMPTY_FOLDERS to RuleState.ofFiles(listOf(FoundFile("$phone/Empty", 0, 1, isDir = true))),
            CleanRule.TRASH to RuleState.ofTrash(500_000_000, 3),
        )
        // big (once) + both copies (Large lists the kept one too) + Trash.
        assertEquals(2_000_000_000L + 2_000_000_000L + 500_000_000L, CleanSummary.couldFree(rules))
        assertEquals("You could free 4.5 GB", CleanText.couldFree(CleanSummary.couldFree(rules)))
        assertEquals("You could free 0 B", CleanText.couldFree(0))
    }

    @Test fun ruleStateTotals() {
        val s = RuleState.ofGroups(listOf(DupGroup("k", 10, listOf(f("/a", 10), f("/b", 10), f("/c", 10)))))
        assertEquals(20L, s.bytes)
        assertEquals(2, s.count)
        assertTrue(s.checked && !s.running)
    }

    @Test fun storageLegend() {
        assertEquals("GB", CleanText.legendUnit(listOf(38_400_000_000, 4_500_000_000)))
        assertEquals("MB", CleanText.legendUnit(listOf(800_000_000, 0)))
        assertEquals("38.4", CleanText.legendNumber(38_400_000_000, "GB"))
        assertEquals("0.3", CleanText.legendNumber(300_000_000, "GB"))
        assertEquals("800.0", CleanText.legendNumber(800_000_000, "MB"))
        val split = StorageSplit(images = 38_400_000_000, videos = 21_800_000_000, apps = 16_600_000_000, audio = 5_100_000_000)
        assertEquals(4_500_000_000L, split.other(86_400_000_000))
        assertEquals(0L, split.other(1))
        assertEquals(
            "Images 38.4 GB, videos 21.8 GB, apps 16.6 GB, audio 5.1 GB, other 4.5 GB, free 41.6 GB",
            CleanText.storageDescription(split, 86_400_000_000, 41_600_000_000),
        )
    }

    @Test fun ruleNamesParse() {
        assertEquals(CleanRule.OLD_DOWNLOADS, CleanRule.parse("OLD_DOWNLOADS"))
        assertEquals(CleanRule.USED_APKS, CleanRule.parse("used_apks"))
        assertEquals(null, CleanRule.parse("nope"))
        assertFalse(CleanRule.TRASH in CleanRule.LISTS)
    }

    private fun f(path: String, size: Long, modified: Long = now) = FoundFile(path, size, modified)
}
