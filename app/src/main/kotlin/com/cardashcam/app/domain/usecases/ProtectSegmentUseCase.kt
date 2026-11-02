package com.cardashcam.app.domain.usecases

import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.contracts.RecordingController

class ProtectSegmentUseCase(
    private val controller: RecordingController
) {
    suspend operator fun invoke(): AppResult<Unit> {
        return controller.protectActiveSegment()
    }
}
