package com.iwankurnia.files.core

import com.iwankurnia.files.core.ui.Parallax
import org.junit.Assert.assertEquals
import org.junit.Test

class ParallaxTest {
    private val eps = 0.001f

    @Test fun atRestTheTitleIsStillAndSolid() {
        val f = Parallax.of(0f, 200f)
        assertEquals(0f, f.shift, eps)
        assertEquals(1f, f.alpha, eps)
    }

    @Test fun itDriftsAtSeventyPercentOfTheScroll() {
        // Scrolling 100 px moves the page up 100 px; the title is pushed back down 30 px, so it moves 70.
        assertEquals(30f, Parallax.of(100f, 200f).shift, eps)
    }

    @Test fun itHasFadedOnceThePageMovesSixtyPercentOfItsHeight() {
        assertEquals(0.5f, Parallax.of(60f, 200f).alpha, eps)
        assertEquals(0f, Parallax.of(120f, 200f).alpha, eps)
        assertEquals(0f, Parallax.of(900f, 200f).alpha, eps)
    }

    @Test fun beforeItReachesTheTopNothingMoves() {
        // A title below a back button item has a positive offset until the button has scrolled away.
        val f = Parallax.of(-80f, 200f)
        assertEquals(0f, f.shift, eps)
        assertEquals(1f, f.alpha, eps)
    }

    @Test fun aZeroHeightTitleDoesNotDivideByZero() {
        assertEquals(0f, Parallax.of(10f, 0f).alpha, eps)
    }
}
