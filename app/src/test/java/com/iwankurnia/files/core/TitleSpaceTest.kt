package com.iwankurnia.files.core

import androidx.compose.ui.unit.dp
import com.iwankurnia.files.core.ui.TitleSpace
import org.junit.Assert.assertEquals
import org.junit.Test

class TitleSpaceTest {
    @Test fun contentStartsAtTheChosenShare() {
        // 900 dp window, block starts 40 dp down: the block, AFTER and GAP end at CONTENT_AT.
        val block = TitleSpace.blockHeight(900.dp, top = 40.dp)
        assertEquals(900 * TitleSpace.CONTENT_AT, (40.dp + block + TitleSpace.AFTER + TitleSpace.GAP).value, 0.01f)
    }

    @Test fun aTitleWithoutATopRowGetsMoreSpace() {
        val withRow = TitleSpace.blockHeight(900.dp, top = 112.dp)
        val withoutRow = TitleSpace.blockHeight(900.dp, top = 40.dp)
        assertEquals(72f, (withoutRow - withRow).value, 0.01f)
    }

    @Test fun neverTooSmall() {
        assertEquals(TitleSpace.MIN, TitleSpace.blockHeight(360.dp, top = 112.dp))
    }
}
