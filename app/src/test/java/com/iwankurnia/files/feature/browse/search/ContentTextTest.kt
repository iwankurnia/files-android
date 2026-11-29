package com.iwankurnia.files.feature.browse.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ContentTextTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zip(name: String, parts: Map<String, String>): File {
        val f = tmp.newFile(name)
        ZipOutputStream(f.outputStream()).use { z ->
            parts.forEach { (path, body) ->
                z.putNextEntry(ZipEntry(path))
                z.write(body.toByteArray())
                z.closeEntry()
            }
        }
        return f
    }

    @Test fun wordXmlBecomesPlainText() {
        val xml = "<w:document><w:body><w:p><w:r><w:t>Hel</w:t></w:r><w:r><w:t>lo</w:t></w:r></w:p>" +
            "<w:p><w:r><w:t xml:space=\"preserve\">World &amp; co</w:t></w:r><w:r><w:tab/><w:t>end</w:t></w:r></w:p></w:body></w:document>"
        assertEquals("Hello World & co end", ContentText.xmlToText(xml))
    }

    @Test fun entities() {
        assertEquals("<a> AB \"q\" ' &lt;", ContentText.decodeEntities("&lt;a&gt; &#65;&#x42; &quot;q&quot; &apos; &amp;lt;"))
        assertEquals("&bogus;", ContentText.decodeEntities("&bogus;"))
    }

    @Test fun whichPartsHoldTheWords() {
        val pptx = listOf("ppt/slides/slide10.xml", "ppt/slides/slide2.xml", "ppt/slides/slide1.xml", "ppt/notesSlides/notesSlide1.xml")
        assertEquals(listOf("ppt/slides/slide1.xml", "ppt/slides/slide2.xml", "ppt/slides/slide10.xml"), ContentText.textParts("pptx", pptx))
        val docx = listOf("word/document.xml", "word/header1.xml", "word/styles.xml")
        assertEquals(listOf("word/document.xml", "word/header1.xml"), ContentText.textParts("docx", docx))
        assertEquals(listOf("xl/sharedStrings.xml"), ContentText.textParts("xlsx", listOf("xl/workbook.xml", "xl/sharedStrings.xml")))
        assertEquals(listOf("content.xml"), ContentText.textParts("odt", listOf("content.xml", "styles.xml")))
        assertEquals(emptyList<String>(), ContentText.textParts("pdf", listOf("content.xml")))
    }

    @Test fun readsDocxAndXlsx() {
        val docx = zip(
            "Car insurance 2026.docx",
            mapOf("word/document.xml" to "<w:document><w:p><w:r><w:t>Please send the invoice with the claim form to us.</w:t></w:r></w:p></w:document>"),
        )
        assertEquals("Please send the invoice with the claim form to us.", ContentText.officeText(docx))
        val s = ContentText.findInOffice(docx, "INVOICE")!!
        assertEquals("invoice", s.match)
        assertEquals("Please send the ", s.before)

        val xlsx = zip("Budget.xlsx", mapOf("xl/sharedStrings.xml" to "<sst><si><t>Budget</t></si><si><t>Rent</t></si></sst>"))
        assertEquals("Budget Rent", ContentText.officeText(xlsx))
        assertNull(ContentText.findInOffice(xlsx, "invoice"))
    }

    @Test fun brokenOfficeFileIsSkipped() {
        val f = tmp.newFile("broken.docx").apply { writeText("not a zip") }
        assertNull(ContentText.officeText(f))
    }

    @Test fun textFileLineByLine() {
        val f = tmp.newFile("router-notes.txt").apply {
            writeText("Router admin page: 192.168.1.1\nWi-Fi name: Rumah\nISP says the invoice number is on the back of the modem\n")
        }
        val s = ContentText.find(f, "invoice")
        assertNotNull(s)
        assertEquals("ISP says the ", s!!.before)
        assertNull(ContentText.find(f, "password"))
        // Kinds that aren't read inside are skipped.
        assertNull(ContentText.find(tmp.newFile("photo.jpg"), "invoice"))
    }
}
