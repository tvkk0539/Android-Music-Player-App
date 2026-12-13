package com.example

import com.example.cloud.GoogleDriveVaultClient
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoogleDriveVaultClientTest {

    @Test
    fun `isValidDriveId accepts valid Google Drive IDs and rejects injection payloads`() {
        assertTrue(GoogleDriveVaultClient.isValidDriveId("1AbCdefGhIJ_klmnOP-qrstUVWX234567"))
        assertTrue(GoogleDriveVaultClient.isValidDriveId("0B1234567890abcdef"))

        assertFalse(GoogleDriveVaultClient.isValidDriveId(""))
        assertFalse(GoogleDriveVaultClient.isValidDriveId("short"))
        assertFalse(GoogleDriveVaultClient.isValidDriveId("abc' or '1'='1"))
        assertFalse(GoogleDriveVaultClient.isValidDriveId("../etc/passwd"))
        assertFalse(GoogleDriveVaultClient.isValidDriveId("1AbCdefGhIJ/files?q=all"))
        assertFalse(GoogleDriveVaultClient.isValidDriveId("1AbCdefGhIJ\nInjected"))
    }

    @Test
    fun `parseRfc3339Millis parses fractional and whole-second UTC timestamps`() {
        val withMillis = GoogleDriveVaultClient.parseRfc3339Millis("2026-05-14T10:30:45.123Z")
        val withoutMillis = GoogleDriveVaultClient.parseRfc3339Millis("2026-05-14T10:30:45Z")
        val invalid = GoogleDriveVaultClient.parseRfc3339Millis("not-a-date")

        assertTrue(withMillis > 0L)
        assertTrue(withoutMillis > 0L)
        assertEquals(123L, withMillis - withoutMillis)
        assertEquals(0L, invalid)
    }

    @Test
    fun `parseSnapshotJson extracts Drive file fields and PureBit appProperties`() {
        val client = GoogleDriveVaultClient(OkHttpClient())
        val json = JSONObject(
            """
            {
              "id": "1PureBitVaultFileId_123456789",
              "name": "purebit_vault_20260514_103045.db",
              "size": "131072",
              "modifiedTime": "2026-05-14T10:30:45.000Z",
              "appProperties": {
                "purebit_vault": "1",
                "track_count": "42",
                "album_count": "7",
                "playlist_count": "3",
                "device_model": "Google Pixel 9 Pro",
                "app_version": "1.0"
              }
            }
            """.trimIndent()
        )

        val snapshot = client.parseSnapshotJson(json)
        assertEquals("1PureBitVaultFileId_123456789", snapshot.fileId)
        assertEquals("purebit_vault_20260514_103045.db", snapshot.name)
        assertEquals(131072L, snapshot.sizeBytes)
        assertTrue(snapshot.modifiedTimeMs > 0L)
        assertEquals(42, snapshot.trackCount)
        assertEquals(7, snapshot.albumCount)
        assertEquals(3, snapshot.playlistCount)
        assertEquals("Google Pixel 9 Pro", snapshot.deviceModel)
        assertEquals("1.0", snapshot.appVersion)
    }
}
