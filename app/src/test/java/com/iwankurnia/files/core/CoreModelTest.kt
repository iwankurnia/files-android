package com.iwankurnia.files.core

import com.iwankurnia.files.core.model.FileKind
import com.iwankurnia.files.core.model.LocalLoc
import com.iwankurnia.files.core.model.NetLoc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.core.model.decodeLocs
import com.iwankurnia.files.core.model.encode
import com.iwankurnia.files.core.model.encodeLocs
import com.iwankurnia.files.core.model.extensionOf
import com.iwankurnia.files.core.ui.formatBytes
import com.iwankurnia.files.core.ui.formatWhen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class CoreModelTest {
    @Test fun locRoundTrips() {
        val a = LocalLoc("/storage/emulated/0/Download/a b.pdf")
        val b = NetLoc("nas-1", "/media/Films")
        assertEquals(a, decodeLoc(a.encode()))
        assertEquals(b, decodeLoc(b.encode()))
        assertEquals(listOf(a, b), decodeLocs(listOf(a, b).encodeLocs()))
        assertEquals(emptyList<Any>(), decodeLocs(""))
    }

    @Test fun parentsAndChildren() {
        assertEquals(LocalLoc("/storage/emulated/0"), LocalLoc("/storage/emulated/0/Download").parent())
        assertEquals(LocalLoc("/storage/emulated/0/Download/x.txt"), LocalLoc("/storage/emulated/0/Download").child("x.txt"))
        assertEquals(NetLoc("n", "/"), NetLoc("n", "/media").parent())
        assertNull(NetLoc("n", "").parent())
        assertEquals("Download", LocalLoc("/storage/emulated/0/Download").name)
    }

    @Test fun kindsFromNames() {
        assertEquals(FileKind.PDF, FileKind.of("Boarding pass.PDF"))
        assertEquals(FileKind.ARCHIVE, FileKind.of("backup.tar.gz"))
        assertEquals("tgz", extensionOf("backup.tar.gz"))
        assertEquals(FileKind.OTHER, FileKind.of(".nomedia"))
        assertEquals(FileKind.APK, FileKind.of("signal-7.21.apk"))
        assertEquals(FileKind.TEXT, FileKind.of("Wedding 2024.en.srt"))
    }

    @Test fun formatting() {
        assertEquals("412 KB", formatBytes(412_000))
        assertEquals("1.2 GB", formatBytes(1_229_000_000))
        assertEquals("412 MB", formatBytes(412_000_000))
        assertEquals("6.1 MB", formatBytes(6_100_000))
        assertEquals("100 MB", formatBytes(99_960_000))
        val now = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 30, 12, 0) }.timeInMillis
        val day = 86_400_000L
        assertEquals("Today", formatWhen(now - 3_600_000, now))
        assertEquals("Yesterday", formatWhen(now - day, now))
        assertEquals("3 days ago", formatWhen(now - 3 * day, now))
        assertEquals("20 Nov", formatWhen(now - 10 * day, now))
    }
}
