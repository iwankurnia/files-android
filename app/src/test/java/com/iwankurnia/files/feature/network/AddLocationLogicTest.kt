package com.iwankurnia.files.feature.network

import com.iwankurnia.files.feature.network.AddLocationViewModel.Companion.hostProblem
import com.iwankurnia.files.feature.network.data.LocationKind
import com.iwankurnia.files.feature.network.source.LocationTester
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Add location form's logic that runs without a phone: addresses, start folders, Test runs. */
@OptIn(ExperimentalCoroutinesApi::class)
class AddLocationLogicTest {
    @Test fun webDavAddressesTheUrlBuilderRefusesAreCaughtInTheForm() {
        for (host in listOf("nas.local:", "user@nas", "nas#2", "fe80::1%wlan0", "files?.lan")) {
            assertNotNull(host, hostProblem(LocationKind.WEBDAV, host, https = true))
        }
        for (host in listOf("nas.local", "192.168.1.10", "fe80::1", "files.office.lan")) {
            assertNull(host, hostProblem(LocationKind.WEBDAV, host, https = true))
            assertNull(host, hostProblem(LocationKind.WEBDAV, host, https = false))
        }
    }

    @Test fun everyKindRefusesEmptyAndSlashedAddresses() {
        for (kind in LocationKind.entries) {
            assertEquals("Type the address of the computer or server.", hostProblem(kind, "", true))
            assertNotNull(hostProblem(kind, "nas/share", true))
            assertNotNull(hostProblem(kind, "\\\\nas", true))
            assertNotNull(hostProblem(kind, "my nas", true))
            assertNull(hostProblem(kind, "192.168.1.10", true))
        }
        // SFTP and SMB connect with plain sockets, which take a scoped IPv6 address.
        assertNull(hostProblem(LocationKind.SFTP, "fe80::1%wlan0", true))
    }

    @Test fun sftpStartFoldersResolveInsideHome() {
        assertEquals("/home/pi", LocationTester.startIn("/home/pi", ""))
        assertEquals("/home/pi", LocationTester.startIn("/home/pi/", "~"))
        assertEquals("/home/pi/Music/Live", LocationTester.startIn("/home/pi", "~/Music/Live/"))
        assertEquals("/home/pi/Music", LocationTester.startIn("/home/pi", "Music"))
        assertEquals("/", LocationTester.startIn("/", ""))
        assertEquals("/", LocationTester.startIn("", ""))
        assertEquals("/docs", LocationTester.startIn("/", "~/docs"))
    }

    @Test fun anEditDropsTheTestInFlight() = runTest {
        val tests = LatestOnly(this)
        val applied = mutableListOf<String>()
        tests.launch({ delay(1_000); "old server's key" }) { applied += it }
        advanceTimeBy(500)
        assertTrue(tests.running)
        tests.cancel()
        advanceUntilIdle()
        assertEquals(emptyList<String>(), applied)
        assertFalse(tests.running)
    }

    @Test fun aNewTestReplacesTheOneInFlight() = runTest {
        val tests = LatestOnly(this)
        val applied = mutableListOf<String>()
        tests.launch({ delay(1_000); "first" }) { applied += it }
        tests.launch({ delay(10); "second" }) { applied += it }
        advanceUntilIdle()
        assertEquals(listOf("second"), applied)
    }

    @Test fun aTestThatFinishesIsApplied() = runTest {
        val tests = LatestOnly(this)
        var applied: String? = null
        tests.launch({ delay(10); "done" }) { applied = it }
        advanceUntilIdle()
        assertEquals("done", applied)
        assertFalse(tests.running)
    }
}
