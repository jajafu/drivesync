package com.drivesync.app.drive

import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GoogleDriveClientMultipartTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun buildMultipartUploadBody_serializesRelatedPartsWithoutUnexpectedHeaderError() {
        val sampleFile = File(tempFolder.root, "photo.png").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        }
        val metadataJson = """{"name":"photo.png","parents":["root"]}"""

        val body = GoogleDriveClient.buildMultipartUploadBody(
            metadataJson = metadataJson,
            localFile = sampleFile,
            mimeType = "image/png"
        )

        assertEquals("multipart", body.contentType().type)
        assertEquals("related", body.contentType().subtype)
        assertEquals(2, body.size)

        val buffer = Buffer()
        body.writeTo(buffer)
        val serialized = buffer.readUtf8()

        assertTrue(serialized.contains("Content-Type: application/json; charset=utf-8"))
        assertTrue(serialized.contains(metadataJson))
        assertTrue(serialized.contains("Content-Type: image/png"))
    }

    @Test
    fun buildMultipartUploadBody_fallsBackToOctetStreamForInvalidMimeType() {
        val sampleFile = File(tempFolder.root, "weird.bin").apply {
            writeText("hello")
        }

        val body = GoogleDriveClient.buildMultipartUploadBody(
            metadataJson = """{"name":"weird.bin"}""",
            localFile = sampleFile,
            mimeType = "not a valid mime"
        )

        val buffer = Buffer()
        body.writeTo(buffer)
        val serialized = buffer.readUtf8()

        assertTrue(serialized.contains("Content-Type: application/octet-stream"))
        assertTrue(serialized.contains("hello"))
    }
}
