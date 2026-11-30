package com.iwankurnia.files.feature.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerLogicTest {
    // ---- text ----

    @Test fun detectsEncodings() {
        assertEquals("UTF-8", TextLogic.detect("plain ascii".toByteArray()).label)
        assertEquals(Charsets.UTF_8, TextLogic.detect("café · ŝ".toByteArray(Charsets.UTF_8)).charset)

        val bom8 = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "hi".toByteArray()
        val e8 = TextLogic.detect(bom8)
        assertEquals(Charsets.UTF_8, e8.charset)
        assertEquals(3, e8.bom.size)
        assertEquals("hi", TextLogic.decode(bom8, bom8.size, e8))

        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "hé".toByteArray(Charsets.UTF_16LE)
        val eLe = TextLogic.detect(le)
        assertEquals(Charsets.UTF_16LE, eLe.charset)
        assertEquals("UTF-16", eLe.label)
        assertEquals("hé", TextLogic.decode(le, le.size, eLe))

        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "hé".toByteArray(Charsets.UTF_16BE)
        assertEquals(Charsets.UTF_16BE, TextLogic.detect(be).charset)

        val latin = "café".toByteArray(Charsets.ISO_8859_1)
        val eL = TextLogic.detect(latin)
        assertEquals("ISO-8859-1", eL.label)
        assertEquals("café", TextLogic.decode(latin, latin.size, eL))
    }

    @Test fun cutOffCharacterAtTheEndIsStillUtf8() {
        val full = "abc é".toByteArray(Charsets.UTF_8)
        val cut = full.copyOf(full.size - 1)
        assertEquals("ISO-8859-1", TextLogic.detect(cut, cut.size, truncated = false).label)
        assertEquals("UTF-8", TextLogic.detect(cut, cut.size, truncated = true).label)
    }

    @Test fun encodeFallsBackToUtf8() {
        val latin = TextLogic.detect("café".toByteArray(Charsets.ISO_8859_1))
        val (ok, used) = TextLogic.encode("résumé", latin)
        assertEquals(latin, used)
        assertEquals("résumé", String(ok, Charsets.ISO_8859_1))
        val (b, used2) = TextLogic.encode("emoji 😀", latin)
        assertEquals("UTF-8", used2.label)
        assertEquals("emoji 😀", String(b, Charsets.UTF_8))
        val bom = TextLogic.detect(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 'a'.code.toByte()))
        val (withBom, _) = TextLogic.encode("a", bom)
        assertEquals(4, withBom.size)
    }

    @Test fun splitsLines() {
        assertEquals(listOf("a", "b"), TextLogic.lines("a\nb\n"))
        assertEquals(listOf("a", "", "b"), TextLogic.lines("a\r\n\r\nb"))
        assertEquals(listOf(""), TextLogic.lines(""))
        assertEquals("\r\n", TextLogic.lineEnding("a\r\nb"))
        assertEquals("\n", TextLogic.lineEnding("a\nb"))
    }

    @Test fun headings() {
        assertTrue(TextLogic.isHeading("# Home network"))
        assertTrue(TextLogic.isHeading("## ISP"))
        assertTrue(TextLogic.isHeading("###### Six"))
        assertFalse(TextLogic.isHeading("#hashtag"))
        assertFalse(TextLogic.isHeading("####### seven"))
        assertFalse(TextLogic.isHeading("Router # admin"))
        assertFalse(TextLogic.isHeading("# "))
    }

    @Test fun findsEveryMatchIgnoringCase() {
        val lines = listOf("NAS at home", "the nas share", "nothing")
        val m = TextLogic.findAll(lines, "nas")
        assertEquals(listOf(TextLogic.Match(0, 0, 3), TextLogic.Match(1, 4, 7)), m)
        assertEquals(2, TextLogic.findAll(listOf("aaaa"), "aa").size)
        assertTrue(TextLogic.findAll(lines, "").isEmpty())
        assertEquals(1, TextLogic.findAll(listOf("x x x x"), "x", max = 1).size)
    }

    // ---- subtitles ----

    @Test fun subtitleSiblings() {
        val names = listOf(
            "Wedding 2024.mp4", "Wedding 2024.srt", "wedding 2024.EN.srt", "Wedding 2024.id.vtt",
            "Wedding 2024.en.forced.srt", "Wedding 2023.srt", "Wedding 2024 extra.srt", "notes.txt", "Wedding 2024.English.srt",
        )
        val found = SubtitleMatch.siblings("Wedding 2024.mp4", names)
        assertEquals("Wedding 2024.srt", found.first().name)
        assertEquals(null, found.first().language)
        val byName = found.associateBy { it.name }
        assertEquals("EN", byName["wedding 2024.EN.srt"]?.language)
        assertEquals("id", byName["Wedding 2024.id.vtt"]?.language)
        assertTrue(byName["Wedding 2024.id.vtt"]!!.isVtt)
        assertEquals("en", byName["Wedding 2024.en.forced.srt"]?.language)
        assertEquals(null, byName["Wedding 2024.English.srt"]?.language)
        assertFalse(names.filter { it.startsWith("Wedding 2023") || it.contains("extra") }.any { it in byName })
        assertEquals(5, found.size)
        assertTrue(SubtitleMatch.siblings("clip.mkv", listOf("other.srt")).isEmpty())
    }

    @Test fun speedLabels() {
        assertEquals("1×", Speeds.label(1f))
        assertEquals("1.25×", Speeds.label(1.25f))
        assertEquals("0.75×", Speeds.label(0.75f))
        assertEquals("2×", Speeds.label(2f))
    }

    // ---- pdf ----

    @Test fun pageIndicatorFollowsTheMiddle() {
        val items = listOf(PdfLogic.Visible(0, -500, 1000), PdfLogic.Visible(1, 520, 1000))
        assertEquals(1, PdfLogic.currentPage(items, -100, 1500))
        assertEquals(0, PdfLogic.currentPage(items, -500, 600))
        // In the gap between pages: the one with more of itself showing.
        val gap = listOf(PdfLogic.Visible(3, -900, 1000), PdfLogic.Visible(4, 120, 1000))
        assertEquals(4, PdfLogic.currentPage(gap, 0, 230))
        assertEquals(-1, PdfLogic.currentPage(emptyList(), 0, 100))
        assertEquals("1 / 2", PdfLogic.label(0, 2))
        assertEquals("2 / 2", PdfLogic.label(5, 2))
    }

    @Test fun renderSizes() {
        assertEquals(1, PdfLogic.renderScale(1f))
        assertEquals(2, PdfLogic.renderScale(2f))
        assertEquals(3, PdfLogic.renderScale(5f))
        assertEquals(1000, PdfLogic.renderWidth(1000, 1f, 1.41f))
        val w = PdfLogic.renderWidth(1000, 5f, 1.41f)
        assertTrue(w.toLong() * (w * 1.41f).toLong() <= 12_000_000L)
        assertTrue(PdfLogic.renderWidth(3000, 3f, 1f) <= 4096)
    }

    @Test fun darkPagesKeepHues() {
        val m = PdfLogic.darkMatrix()
        val white = PdfLogic.apply(m, 255f, 255f, 255f)
        val black = PdfLogic.apply(m, 0f, 0f, 0f)
        assertTrue(white.all { it < 40f })
        assertTrue(black.all { it > 200f })
        val red = PdfLogic.apply(m, 255f, 0f, 0f)
        assertTrue("red stays reddish: ${red.toList()}", red[0] > red[1] + 40 && red[0] > red[2] + 40)
        val blue = PdfLogic.apply(m, 0f, 0f, 255f)
        assertTrue("blue stays bluish: ${blue.toList()}", blue[2] > blue[0] && blue[2] > blue[1])
    }

    // ---- apk ----

    @Test fun permissionsDangerousFirst() {
        val perms = listOf(
            ApkLogic.Perm("android.permission.INTERNET", "Have full network access", false),
            ApkLogic.Perm("android.permission.CAMERA", "Take pictures and videos", true),
            ApkLogic.Perm("android.permission.READ_CONTACTS", "Read your contacts", true),
            ApkLogic.Perm("android.permission.VIBRATE", "Control vibration", false),
            ApkLogic.Perm("android.permission.CAMERA", "Take pictures and videos", true),
        )
        val ordered = ApkLogic.order(perms)
        assertEquals(
            listOf("Read your contacts", "Take pictures and videos", "Control vibration", "Have full network access"),
            ordered.map { it.label },
        )
        assertEquals("Receive boot completed", ApkLogic.fallbackLabel("android.permission.RECEIVE_BOOT_COMPLETED"))
    }

    @Test fun apkFacts() {
        assertEquals("9", ApkLogic.androidVersion(28))
        assertEquals("12L", ApkLogic.androidVersion(32))
        assertEquals("17", ApkLogic.androidVersion(37))
        assertEquals("API 45", ApkLogic.androidVersion(45))
        val digest = ByteArray(32) { it.toByte() }
        assertEquals("00 01 02 03 04 05 06 07 … 1C 1D 1E 1F", ApkLogic.fingerprint(digest))
        assertEquals(ApkLogic.Compare.NEWER, ApkLogic.compare(10, 9))
        assertEquals(ApkLogic.Compare.SAME, ApkLogic.compare(9, 9))
        assertEquals(ApkLogic.Compare.OLDER, ApkLogic.compare(8, 9))
        assertEquals(ApkLogic.Compare.NOT_INSTALLED, ApkLogic.compare(8, null))
        assertEquals("Update app", ApkLogic.installLabel(ApkLogic.Compare.NEWER))
        assertEquals("Reinstall", ApkLogic.installLabel(ApkLogic.Compare.SAME))
        assertEquals(
            listOf("arm64-v8a", "armeabi-v7a", "x86_64"),
            ApkLogic.abis(sequenceOf("lib/x86_64/a.so", "lib/armeabi-v7a/a.so", "classes.dex", "lib/arm64-v8a/a.so", "lib/arm64-v8a/b.so")),
        )
    }

    // ---- reading to the end, saving through a temp file ----

    /** Hands out at most [step] bytes per read, like a slow network stream. */
    private class Trickle(private val data: ByteArray, private val step: Int) : java.io.InputStream() {
        private var pos = 0
        override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            val n = minOf(len, step, data.size - pos)
            System.arraycopy(data, pos, b, off, n)
            pos += n
            return n
        }
    }

    private fun content(n: Int) = ByteArray(n) { (it % 251).toByte() }

    @Test fun readsToTheEndWhateverTheListedSize() {
        val data = content(100_000)
        // A WebDAV listing without a length says 0; the file is still read in full.
        for (hint in listOf(0L, -1L, 10L, 100_000L, 5_000_000L)) {
            val r = TextLogic.readCapped(Trickle(data, 777), limit = 1_000_000, sizeHint = hint)
            assertEquals("hint $hint", 100_000, r.length)
            assertFalse(r.truncated)
            assertTrue(data.contentEquals(r.bytes.copyOf(r.length)))
        }
        val empty = TextLogic.readCapped(Trickle(ByteArray(0), 10), limit = 1000, sizeHint = 0)
        assertEquals(0, empty.length)
        assertFalse(empty.truncated)
    }

    @Test fun truncatedOnlyWhenMoreFollowsTheLimit() {
        val exact = TextLogic.readCapped(Trickle(content(4096), 100), limit = 4096, sizeHint = 4096)
        assertEquals(4096, exact.length)
        assertFalse(exact.truncated)
        val over = TextLogic.readCapped(Trickle(content(4097), 100), limit = 4096, sizeHint = 10)
        assertEquals(4096, over.length)
        assertTrue(over.truncated)
        assertTrue(content(4096).contentEquals(over.bytes.copyOf(over.length)))
    }

    @Test fun saveGoesThroughAHiddenSiblingUnlessTheBackendReplacesWhole() {
        assertEquals(
            "/storage/emulated/0/Documents/.notes.txt.ab12cd34.saving",
            TextLogic.saveTempPath("/storage/emulated/0/Documents/notes.txt", "notes.txt", "ab12cd34", direct = false),
        )
        // At the top of a network share.
        assertEquals("/.todo.md.t0k3n.saving", TextLogic.saveTempPath("/todo.md", "todo.md", "t0k3n", direct = false))
        // WebDAV PUT already replaces the file whole.
        assertEquals(null, TextLogic.saveTempPath("/share/a.txt", "a.txt", "x", direct = true))
        // A name near the limit still gives a temp name that fits in 255 bytes.
        val long = "é".repeat(120) + ".txt"
        val temp = TextLogic.saveTempPath("/d/$long", long, "ab12cd34", direct = false)!!
        assertEquals("/d/.files-ab12cd34.saving", temp)
        assertTrue(temp.substringAfterLast('/').toByteArray().size <= 255)
    }

    // ---- long lines ----

    @Test fun shortLinesAreOneRowEach() {
        val rows = TextRows(listOf("a", "", "bc"), chunk = 10)
        assertEquals(3, rows.count)
        assertEquals(2, rows.line(2))
        assertEquals(0, rows.start(2))
        assertEquals(2, rows.end(2))
        assertEquals(1, rows.rowOf(1, 0))
    }

    @Test fun longLinesAreCutIntoRows() {
        val long = "x".repeat(25)
        val rows = TextRows(listOf("first", long, "", "last"), chunk = 10)
        // first, 3 rows for the long one, the empty line, last.
        assertEquals(6, rows.count)
        assertEquals(listOf(0, 1, 1, 1, 2, 3), (0 until rows.count).map { rows.line(it) })
        assertEquals(listOf(0, 0, 10, 20, 0, 0), (0 until rows.count).map { rows.start(it) })
        assertEquals(listOf(5, 10, 20, 25, 0, 4), (0 until rows.count).map { rows.end(it) })
        assertEquals(1, rows.rowOf(1, 0))
        assertEquals(2, rows.rowOf(1, 10))
        assertEquals(3, rows.rowOf(1, 24))
        assertEquals(5, rows.rowOf(3, 2))
    }

    @Test fun rowsNeverSplitASurrogatePair() {
        val emoji = "😀"
        val line = "123456789$emoji" + "abc"
        val rows = TextRows(listOf(line), chunk = 10)
        assertEquals(9, rows.end(0))
        assertEquals(emoji + "abc", line.substring(rows.start(1), rows.end(1)))
    }

    // ---- artwork ----

    @Test fun artworkIsDecodedNearItsShownSize() {
        assertEquals(1, MediaLogic.sampleSize(500, 500, 512))
        assertEquals(1, MediaLogic.sampleSize(1000, 1000, 512))
        assertEquals(2, MediaLogic.sampleSize(1024, 1024, 512))
        assertEquals(4, MediaLogic.sampleSize(3000, 2400, 512))
        assertEquals(1, MediaLogic.sampleSize(0, 0, 512))
    }

    @Test fun resolutionUsesTheShorterSide() {
        assertEquals("1080p", Resolution.label(1920, 1080))
        assertEquals("1080p", Resolution.label(1080, 1920))
        assertEquals("720p", Resolution.label(720, 1280))
        assertEquals("2160p", Resolution.label(3840, 2160))
        assertEquals(null, Resolution.label(0, 0))
        assertEquals(null, Resolution.label(1920, 0))
    }
}
