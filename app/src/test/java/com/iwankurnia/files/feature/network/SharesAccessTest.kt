package com.iwankurnia.files.feature.network

import com.iwankurnia.files.core.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who may read the shares, and each app's own switch (SharesProvider, docs/SHARES_PROVIDER.md). */
class SharesAccessTest {
    @Test fun `music and video are recognised, anything else is not`() {
        assertEquals(SharesAccess.Client.MUSIC, SharesAccess.clientOf(listOf("com.iwankurnia.music")))
        assertEquals(SharesAccess.Client.VIDEO, SharesAccess.clientOf(listOf("com.iwankurnia.video")))
        assertNull(SharesAccess.clientOf(listOf("com.iwankurnia.gallery")))
        assertNull(SharesAccess.clientOf(listOf("com.example.music")))
        assertNull(SharesAccess.clientOf(emptyList()))
    }

    @Test fun `both switches are on by default`() {
        val d = AppSettings()
        assertTrue(SharesAccess.enabled(SharesAccess.Client.MUSIC, d))
        assertTrue(SharesAccess.enabled(SharesAccess.Client.VIDEO, d))
    }

    @Test fun `each app has its own switch`() {
        val videoOff = AppSettings(shareWithVideo = false)
        assertTrue(SharesAccess.enabled(SharesAccess.Client.MUSIC, videoOff))
        assertFalse(SharesAccess.enabled(SharesAccess.Client.VIDEO, videoOff))
        val musicOff = AppSettings(shareWithMusic = false)
        assertFalse(SharesAccess.enabled(SharesAccess.Client.MUSIC, musicOff))
        assertTrue(SharesAccess.enabled(SharesAccess.Client.VIDEO, musicOff))
    }

    @Test fun `files itself always sees its own shares`() {
        assertTrue(SharesAccess.enabled(SharesAccess.Client.FILES, AppSettings(shareWithMusic = false, shareWithVideo = false)))
    }

    @Test fun `the off message names the app that asked`() {
        assertTrue(SharesAccess.offMessage(SharesAccess.Client.VIDEO).startsWith("Video's access"))
        assertTrue(SharesAccess.offMessage(SharesAccess.Client.MUSIC).startsWith("Music's access"))
        assertEquals(SharesContract.OFF_MESSAGE, SharesAccess.offMessage(SharesAccess.Client.MUSIC))
    }
}
