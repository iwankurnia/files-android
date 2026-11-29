package com.iwankurnia.files.feature.browse.search

import com.iwankurnia.files.core.data.VolumeKind
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class SearchLogicTest {
    private val day = 86_400_000L
    private val now = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 30, 12, 0, 0) }.timeInMillis

    private fun file(name: String, size: Long = 1_000, modified: Long = now) =
        FileEntry(LocalLoc("/storage/emulated/0/Download/$name"), name, isDir = false, size = size, modified = modified)

    private val folder = FileEntry(LocalLoc("/storage/emulated/0/Invoices"), "Invoices", isDir = true, size = 0, modified = now, childCount = 48)

    @Test fun typeFilter() {
        val docs = SearchFilters(type = TypeFilter.DOCUMENTS)
        assertTrue(docs.matches(file("Invoice.pdf"), now))
        assertTrue(docs.matches(file("notes.txt"), now))
        assertFalse(docs.matches(file("scan.jpg"), now))
        assertFalse(docs.matches(folder, now))
        val folders = SearchFilters(type = TypeFilter.FOLDERS)
        assertTrue(folders.matches(folder, now))
        assertFalse(folders.matches(file("a.pdf"), now))
        assertTrue(SearchFilters().matches(folder, now))
        assertTrue(SearchFilters(type = TypeFilter.ARCHIVES).matches(file("Invoices-2024.zip"), now))
    }

    @Test fun timeFilter() {
        val today = SearchFilters(time = TimeFilter.TODAY)
        assertTrue(today.matches(file("a", modified = now - 3_600_000), now))
        assertFalse(today.matches(file("a", modified = now - day), now))
        val week = SearchFilters(time = TimeFilter.WEEK)
        assertTrue(week.matches(file("a", modified = now - 6 * day), now))
        assertFalse(week.matches(file("a", modified = now - 8 * day), now))
        assertEquals(now - 30 * day, TimeFilter.MONTH.since(now))
        assertEquals(0L, TimeFilter.ANY.since(now))
    }

    @Test fun sizeFilter() {
        val big = SearchFilters(size = SizeFilter.OVER_10MB)
        assertTrue(big.matches(file("a.mkv", 12_000_000), now))
        assertFalse(big.matches(file("a.mkv", 5_000_000), now))
        assertFalse(big.matches(folder, now))
        assertTrue(SearchFilters().isDefault)
        assertFalse(SearchFilters(where = Where.OnPlace("n", "Home NAS")).isDefault)
    }

    @Test fun highlightSplitsAroundTheMatch() {
        val h = highlight("Invoice NOV-2026.pdf", "invoice")!!
        assertEquals("", h.before)
        assertEquals("Invoice", h.match)
        assertEquals(" NOV-2026.pdf", h.after)
        val mid = highlight("Car invoice.pdf", " INVOICE ")!!
        assertEquals("Car ", mid.before)
        assertEquals("invoice", mid.match)
        assertNull(highlight("Car.pdf", "invoice"))
        assertNull(highlight("Car.pdf", "  "))
    }

    @Test fun snippetForAShortLine() {
        val s = snippetOf("ISP says the invoice number is on the back of the modem", "invoice")!!
        assertEquals("ISP says the ", s.before)
        assertEquals("invoice", s.match)
        assertEquals(" number is on the back of the modem", s.after)
        assertFalse(s.cutStart)
        assertFalse(s.cutEnd)
    }

    @Test fun snippetCutsLongTextAtWords() {
        val text = "word ".repeat(100) + "Needle" + " tail".repeat(100)
        val s = snippetOf(text, "needle")!!
        assertEquals("Needle", s.match)
        assertTrue(s.cutStart)
        assertTrue(s.cutEnd)
        assertTrue(s.before.length <= 40)
        assertTrue(s.before.startsWith("word"))
        assertTrue(s.after.length <= 60)
        assertTrue(s.after.endsWith("tail"))
    }

    @Test fun snippetCollapsesWhitespaceAndFindsAcrossLines() {
        val s = snippetOf("send the\n\n  invoice\twith the claim", "invoice")!!
        assertEquals("send the ", s.before)
        assertEquals(" with the claim", s.after)
        val across = snippetOf("the big\ninvoice is here", "big invoice")
        assertNotNull(across)
        assertEquals("big invoice", across!!.match)
        assertNull(snippetOf("nothing here", "invoice"))
        assertNull(snippetOf("anything", " "))
    }

    @Test fun countLine() {
        val all = listOf(VolumeKind.INTERNAL, VolumeKind.SD, VolumeKind.USB)
        assertEquals("6 results across phone, SD card and USB", resultCountLine(6, Where.Everywhere, all, false))
        assertEquals("1 result on phone", resultCountLine(1, Where.Everywhere, listOf(VolumeKind.INTERNAL), false))
        assertEquals("Searching…", resultCountLine(0, Where.Everywhere, all, true))
        assertEquals("3 results on Home NAS", resultCountLine(3, Where.OnPlace("n", "Home NAS"), all, false))
        assertEquals("0 results on SD card", resultCountLine(0, Where.OnVolume(VolumeKind.SD, "SD card"), all, false))
    }
}
