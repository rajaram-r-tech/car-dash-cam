package com.cardashcam.app

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.core.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit test validating foundation configuration, constants, and typed result semantics.
 */
class FoundationUnitTest {

    @Test
    fun constants_provisionalValuesMatchArchitecture() {
        assertEquals("Car Dash Cam", Constants.APPLICATION_NAME)
        assertEquals("DCIM/CarDashCam", Constants.MEDIA_RELATIVE_PATH)
        assertEquals(3, Constants.DEFAULT_SEGMENT_DURATION_MINUTES)
        assertEquals(5000L, Constants.GPS_STALENESS_THRESHOLD_MS)
        assertEquals(30, Constants.POWER_DISCONNECT_GRACE_PERIOD_SEC)
        assertEquals(30, Constants.TARGET_FPS)
    }

    @Test
    fun appResult_successDeliversData() {
        val result: AppResult<String> = AppResult.Success("test_data")
        assertTrue(result is AppResult.Success)
        assertEquals("test_data", (result as AppResult.Success).data)
    }

    @Test
    fun appResult_failureDeliversTypedError() {
        val result: AppResult<String> = AppResult.Failure(AppError.StorageFull("Disk full"))
        assertTrue(result is AppResult.Failure)
        val failure = result as AppResult.Failure
        assertTrue(failure.error is AppError.StorageFull)
        assertEquals("Disk full", failure.error.message)
    }
}
