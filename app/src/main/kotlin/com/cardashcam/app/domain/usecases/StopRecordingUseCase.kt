package com.cardashcam.app.domain.usecases

import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.contracts.RecordingController
import com.cardashcam.app.domain.models.StopReason

class StopRecordingUseCase(
    private val controller: RecordingController
) {
    suspend operator fun invoke(
        reason: StopReason = StopReason.USER_REQUESTED
    ): AppResult<Unit> {
        return controller.stopRecording(reason)
    }
}
