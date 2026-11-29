package com.iwankurnia.files.feature.browse.data

import com.iwankurnia.files.core.model.FileKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoriesTest {
    @Test fun extensionListsMatchFileKind() {
        FileKind.entries.filter { it != FileKind.FOLDER && it != FileKind.OTHER }.forEach { kind ->
            val exts = KindExtensions.of(kind)
            assertTrue("$kind has extensions", exts.isNotEmpty())
            exts.forEach { ext -> assertEquals("x.$ext", kind, FileKind.of("x.$ext")) }
        }
        KindExtensions.OFFICE_XML.forEach { assertTrue(it, FileKind.of("x.$it") in setOf(FileKind.DOC, FileKind.SHEET, FileKind.SLIDES)) }
    }

    @Test fun categoryRouteNames() {
        assertEquals(Category.IMAGE, Category.parse("IMAGE"))
        assertEquals(Category.DOCUMENTS, Category.parse("DOCUMENTS"))
        assertEquals(Category.DOCUMENTS, Category.parse("DOC"))
        assertEquals(Category.RECENT, Category.parse("recent"))
        assertEquals(Category.APK, Category.parse("APK"))
        assertNull(Category.parse("SOMETHING"))
    }

    @Test fun whichCategoryAFileIsIn() {
        assertEquals(Category.IMAGE, Category.of("IMG_2041.JPG"))
        assertEquals(Category.VIDEO, Category.of("Wedding 2024.mp4"))
        assertEquals(Category.AUDIO, Category.of("Bengawan Solo.mp3"))
        assertEquals(Category.DOCUMENTS, Category.of("Budget 2027.xlsx"))
        assertEquals(Category.DOCUMENTS, Category.of("router-notes.txt"))
        assertEquals(Category.DOCUMENTS, Category.of("Atomic Habits.epub"))
        assertEquals(Category.ARCHIVE, Category.of("backup.tar.gz"))
        assertEquals(Category.APK, Category.of("signal-7.21.apk"))
        assertNull(Category.of("app.ts"))
        assertNull(Category.of("config.json"))
        assertNull(Category.of("README"))
    }

    @Test fun documentFilters() {
        assertTrue(DocFilter.PDF.matches("Boarding pass.PDF"))
        assertFalse(DocFilter.PDF.matches("x.docx"))
        assertTrue(DocFilter.WORD.matches("Tenancy agreement 2026.docx"))
        assertTrue(DocFilter.SLIDES.matches("Q4 review.pptx"))
        assertTrue(DocFilter.TEXT.matches("Rendang recipe.txt"))
        assertFalse(DocFilter.TEXT.matches("app.log"))
        assertTrue(DocFilter.ALL.matches("anything"))
    }

    @Test fun sqlHelpers() {
        assertEquals("(_display_name LIKE '%.pdf' OR _display_name LIKE '%.doc')", extensionClause("_display_name", listOf("pdf", "doc", "pdf")))
        assertEquals("0", extensionClause("_display_name", emptyList()))
        assertEquals("50\\%\\_off\\\\x", escapeLike("50%_off\\x"))
    }

    @Test fun countNouns() {
        assertEquals("1 PDF", countNoun(1, "PDF", "PDFs"))
        assertEquals("0 PDFs", countNoun(0, "PDF", "PDFs"))
        assertEquals("8,214 images", countNoun(8214, "image", "images"))
    }
}
