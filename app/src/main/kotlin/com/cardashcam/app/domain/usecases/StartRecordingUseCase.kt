package com.cardashcam.app.domain.usecases

import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.contracts.RecordingController
import com.cardashcam.app.domain.models.RecordingConfiguration
import com.cardashcam.app.domain.models.RecordingSession
import com.cardashcam.app.domain.models.RecordingTrigger

class StartRecordingUseCase(
    private val controller: RecordingController
) {
    suspend operator fun invoke(
        trigger: RecordingTrigger = RecordingTrigger.MANUAL,
        configuration: RecordingConfiguration = RecordingConfiguration()
    ): AppResult<RecordingSession> {
        return controller.startRecording(trigger, configuration)
    }
}
