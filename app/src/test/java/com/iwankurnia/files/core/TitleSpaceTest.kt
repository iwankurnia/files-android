package com.iwankurnia.files.core

import androidx.compose.ui.unit.dp
import com.iwankurnia.files.core.ui.TitleSpace
import org.junit.Assert.assertEquals
import org.junit.Test

class TitleSpaceTest {
    @Test fun aShareOfTheScreenOnPhones() {
        assertEquals(TitleSpace.SHARE * 900, TitleSpace.of(900.dp).value, 0.01f)
    }

    @Test fun neverTooSmallInLandscape() {
        assertEquals(TitleSpace.MIN, TitleSpace.of(360.dp))
    }

    @Test fun neverTooTallOnTablets() {
        assertEquals(TitleSpace.MAX, TitleSpace.of(1400.dp))
    }
}
