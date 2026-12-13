package com.example

import com.example.data.vault.VaultBackupManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultBackupHeaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun hasValidSqliteMagicHeader_acceptsTrueSqliteFileAndRejectsGarbage() {
        val valid = tempFolder.newFile("valid.db")
        valid.writeBytes("SQLite format 3\u0000extra_pages_here".toByteArray(Charsets.US_ASCII))
        assertTrue(VaultBackupManager.hasValidSqliteMagicHeader(valid))

        val mp3File = tempFolder.newFile("song.mp3")
        mp3File.writeBytes("ID3\u0003\u0000not_a_database_file".toByteArray(Charsets.US_ASCII))
        assertFalse(VaultBackupManager.hasValidSqliteMagicHeader(mp3File))

        val empty = tempFolder.newFile("empty.db")
        assertFalse(VaultBackupManager.hasValidSqliteMagicHeader(empty))
    }
}
