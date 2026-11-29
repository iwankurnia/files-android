package com.iwankurnia.files.core

import com.iwankurnia.files.core.data.TempCopies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class TempCopiesTest {
    private val cache = File("/data/user/0/com.iwankurnia.files/cache")

    @Test fun kinds() {
        assertEquals(TempCopies.Kind.VAULT, TempCopies.kindOf(cache, "$cache/vault-open/e1de/IMG.jpg"))
        assertEquals(TempCopies.Kind.VAULT, TempCopies.kindOf(cache, "$cache/vault-open/_archive/ab/notes.txt"))
        assertEquals(TempCopies.Kind.ARCHIVE, TempCopies.kindOf(cache, "$cache/archive-open/c89f/receipt-1.txt"))
        assertEquals(TempCopies.Kind.NETWORK, TempCopies.kindOf(cache, "$cache/net-cache/aa/Poster.jpg"))
        assertEquals(TempCopies.Kind.OTHER, TempCopies.kindOf(cache, "$cache/other/x"))
        assertNull(TempCopies.kindOf(cache, "/storage/emulated/0/Download/x.pdf"))
        assertNull(TempCopies.kindOf(cache, "${cache}x/vault-open/a"))
    }
}
