package com.cardashcam.app.recording

import com.cardashcam.app.core.AppResult
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class OutputFileManagerTest {

    private lateinit var tempDir: File
    private lateinit var manager: OutputFileManager

    @Before
    fun setUp() {
        tempDir = File(System.getProperty("java.io.tmpdir"), "dashcam_output_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        manager = OutputFileManager(tempDir)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun createStagingFile_createsExpectedFormat() {
        val result = manager.createStagingFile(sequenceNumber = 0, timestampUtc = 1700000000000L)
        assertTrue(result is AppResult.Success)
        val file = (result as AppResult.Success).data

        assertTrue(file.name.startsWith(OutputFileManager.PREFIX))
        assertTrue(file.name.contains("_seq0_"))
        assertTrue(file.name.endsWith(OutputFileManager.STAGING_SUFFIX))
    }

    @Test
    fun finalizeFile_withValidContent_renamesToMp4() {
        val stagingResult = manager.createStagingFile(sequenceNumber = 0)
        val stagingFile = (stagingResult as AppResult.Success).data
        stagingFile.writeBytes(ByteArray(1024) { 1 })

        val finalizeResult = manager.finalizeFile(stagingFile, isSuccessful = true)
        assertTrue(finalizeResult is AppResult.Success)

        val finalizedFile = (finalizeResult as AppResult.Success).data
        assertTrue(finalizedFile.exists())
        assertTrue(finalizedFile.name.endsWith(OutputFileManager.FINAL_SUFFIX))
        assertFalse(stagingFile.exists())
        assertEquals(1024L, finalizedFile.length())
    }

    @Test
    fun finalizeFile_withZeroBytes_renamesToCorruptAndFails() {
        val stagingResult = manager.createStagingFile(sequenceNumber = 0)
        val stagingFile = (stagingResult as AppResult.Success).data
        stagingFile.createNewFile() // 0 bytes

        val finalizeResult = manager.finalizeFile(stagingFile, isSuccessful = true)
        assertTrue(finalizeResult is AppResult.Failure)

        val corruptFile = File(tempDir, stagingFile.name.replace(OutputFileManager.STAGING_SUFFIX, OutputFileManager.CORRUPT_SUFFIX))
        assertTrue(corruptFile.exists())
        assertFalse(stagingFile.exists())
    }

    @Test
    fun finalizeFile_withUnsuccessfulFlag_renamesToCorruptAndFails() {
        val stagingResult = manager.createStagingFile(sequenceNumber = 1)
        val stagingFile = (stagingResult as AppResult.Success).data
        stagingFile.writeBytes(ByteArray(512) { 2 })

        val finalizeResult = manager.finalizeFile(stagingFile, isSuccessful = false)
        assertTrue(finalizeResult is AppResult.Failure)

        val corruptFile = File(tempDir, stagingFile.name.replace(OutputFileManager.STAGING_SUFFIX, OutputFileManager.CORRUPT_SUFFIX))
        assertTrue(corruptFile.exists())
        assertFalse(stagingFile.exists())
    }

    @Test
    fun cleanupStaging_deletesFile() {
        val stagingResult = manager.createStagingFile(sequenceNumber = 2)
        val stagingFile = (stagingResult as AppResult.Success).data
        stagingFile.writeText("sample data")

        assertTrue(stagingFile.exists())
        manager.cleanupStaging(stagingFile)
        assertFalse(stagingFile.exists())
    }
}
