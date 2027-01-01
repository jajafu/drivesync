package com.drivesync.app.debug

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket

class WirelessDebugPortRecorderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun scanRangeSequentially_detectsRealLocalhostServerSocket() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            val openPort = server.localPort
            val start = (openPort - 2).coerceAtLeast(1)
            val end = (openPort + 2).coerceAtMost(65535)

            val detected = PortScanCore.scanRangeSequentially(
                startPort = start,
                endPort = end,
                probe = { port -> PortScanCore.probeTcpPort("127.0.0.1", port, 30) }
            )

            assertTrue("Expected open port $openPort to be detected", openPort in detected)
        }
    }

    @Test
    fun scanWithRetryAndWrite_overwritesFileOnePortPerLine() = runTest {
        val dir = tempFolder.newFolder("syncdir")
        val existingFile = File(dir, PortScanCore.OUTPUT_FILE_NAME)
        existingFile.writeText("99999\n")

        val outcome = PortScanCore.scanWithRetryAndWrite(
            targetDirs = listOf(dir),
            delayFn = {},
            scanner = { listOf(34567, 41234) }
        )

        assertTrue(outcome.wroteFile)
        assertEquals(1, outcome.attemptsUsed)
        assertEquals(listOf(34567, 41234), outcome.ports)
        assertEquals("34567\n41234\n", existingFile.readText(Charsets.UTF_8))
    }

    @Test
    fun scanWithRetryAndWrite_preservesOldFileAfterThreeRetriesWhenEmpty() = runTest {
        val dir = tempFolder.newFolder("syncdir_empty")
        val existingFile = File(dir, PortScanCore.OUTPUT_FILE_NAME)
        existingFile.writeText("38888\n")

        val delays = mutableListOf<Long>()
        val outcome = PortScanCore.scanWithRetryAndWrite(
            targetDirs = listOf(dir),
            maxRetries = 3,
            retryDelayMs = 10_000L,
            delayFn = { delays += it },
            scanner = { emptyList() }
        )

        assertFalse(outcome.wroteFile)
        assertEquals(4, outcome.attemptsUsed) // initial + 3 retries
        assertEquals(listOf(10_000L, 10_000L, 10_000L), delays)
        assertEquals("38888\n", existingFile.readText(Charsets.UTF_8))
    }

    @Test
    fun scanWithRetryAndWrite_succeedsOnRetryAndStopsEarly() = runTest {
        val dir = tempFolder.newFolder("syncdir_retry")
        var callCount = 0

        val outcome = PortScanCore.scanWithRetryAndWrite(
            targetDirs = listOf(dir),
            maxRetries = 3,
            retryDelayMs = 10_000L,
            delayFn = {},
            scanner = {
                callCount++
                if (callCount == 3) listOf(40123) else emptyList()
            }
        )

        assertTrue(outcome.wroteFile)
        assertEquals(3, outcome.attemptsUsed)
        assertEquals("40123\n", File(dir, PortScanCore.OUTPUT_FILE_NAME).readText(Charsets.UTF_8))
    }
}
