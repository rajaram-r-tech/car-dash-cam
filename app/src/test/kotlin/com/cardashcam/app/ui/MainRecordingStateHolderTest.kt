package com.cardashcam.app.ui

import com.cardashcam.app.domain.models.*
import com.cardashcam.app.domain.power.AutoRecordingState
import com.cardashcam.app.domain.power.PowerSource
import com.cardashcam.app.storage.StorageMonitor
import com.cardashcam.app.storage.StorageStatus
import com.cardashcam.app.ui.recording.MainRecordingStateHolder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.UUID

class MainRecordingStateHolderTest {

    private lateinit var serviceStateFlow: MutableStateFlow<RecordingState>
    private lateinit var autoRecordingStateFlow: MutableStateFlow<AutoRecordingState>
    private lateinit var fakeStorageMonitor: FakeStorageMonitor
    private lateinit var stateHolder: MainRecordingStateHolder

    private val testScope = CoroutineScope(Dispatchers.Default)
    private var virtualTime = 1700000000000L

    private val startActions = mutableListOf<RecordingConfiguration>()
    private var stopActionCallCount = 0
    private var acknowledgeErrorCallCount = 0

    @Before
    fun setUp() {
        serviceStateFlow = MutableStateFlow<RecordingState>(RecordingState.Idle)
        autoRecordingStateFlow = MutableStateFlow(AutoRecordingState())
        fakeStorageMonitor = FakeStorageMonitor(
            availableBytes = 50L * 1024 * 1024 * 1024, // 50 GB
            totalBytes = 128L * 1024 * 1024 * 1024     // 128 GB
        )

        stateHolder = MainRecordingStateHolder(
            serviceState = serviceStateFlow,
            autoRecordingState = autoRecordingStateFlow,
            storageMonitor = fakeStorageMonitor,
            coroutineScope = testScope,
            onStartAction = { config -> startActions.add(config) },
            onStopAction = { stopActionCallCount++ },
            onAcknowledgeErrorAction = { acknowledgeErrorCallCount++ },
            clock = { virtualTime }
        )
        stateHolder.setCameraPermission(true)
        runBlocking { delay(50) }
    }

    @After
    fun tearDown() {
        testScope.cancel()
    }

    // 1. Idle state and available start control
    @Test
    fun idleState_enablesStartControl_andDisablesStopControl() = runBlocking {
        delay(50)
        val state = stateHolder.uiState.value

        assertTrue(state.isIdle)
        assertFalse(state.isRecording)
        assertFalse(state.isStopping)
        assertFalse(state.isActionInProgress)
        assertEquals(0, startActions.size)

        stateHolder.onStartRecordingClicked(RecordingConfiguration(segmentDurationSeconds = 180))
        assertEquals(1, startActions.size)
        assertEquals(180, startActions[0].segmentDurationSeconds)
    }

    // 2. Preparing state and disabled duplicate actions
    @Test
    fun preparingState_disablesDuplicateStartActions() = runBlocking {
        val session = createTestSession()
        serviceStateFlow.value = RecordingState.Preparing(session, RecordingTrigger.MANUAL)
        delay(50)

        val state = stateHolder.uiState.value
        assertTrue(state.isPreparing)
        assertFalse(state.isIdle)

        // Attempt duplicate start
        stateHolder.onStartRecordingClicked()
        assertEquals(0, startActions.size) // duplicate start rejected
    }

    // 3. Active recording state and elapsed duration display
    @Test
    fun activeRecordingState_computesElapsedDurationAccurately() = runBlocking {
        val startTime = virtualTime
        val session = createTestSession(startTime)
        val segment = VideoSegment("seg-0", session.id, 0, startTime)

        serviceStateFlow.value = RecordingState.Recording(session, segment)
        delay(50)

        var state = stateHolder.uiState.value
        assertTrue(state.isRecording)
        assertEquals("00:00", state.formattedDuration())

        // Advance virtual time by 3 minutes and 42 seconds (222 seconds)
        virtualTime = startTime + 222_000L
        delay(600) // allow ticker tick

        state = stateHolder.uiState.value
        assertEquals("03:42", state.formattedDuration())
    }

    // 4. Stopping state
    @Test
    fun stoppingState_reflectsStoppingAndDisablesDuplicateStop() = runBlocking {
        val session = createTestSession()
        serviceStateFlow.value = RecordingState.Stopping(session, null, StopReason.USER_REQUESTED)
        delay(50)

        val state = stateHolder.uiState.value
        assertTrue(state.isStopping)
        assertFalse(state.isRecording)

        // Attempt duplicate stop
        stateHolder.onStopRecordingClicked()
        assertEquals(0, stopActionCallCount) // rejected
    }

    // 5. Error state and recovery messaging
    @Test
    fun errorState_displaysActionableMessageAndHandlesRecovery() = runBlocking {
        val error = RecordingError.CameraUnavailable("Sensor disconnected")
        serviceStateFlow.value = RecordingState.Error(null, error, isRecoverable = true)
        delay(50)

        val state = stateHolder.uiState.value
        assertTrue(state.isError)
        assertTrue(state.userFeedbackMessage?.contains("Sensor disconnected") == true)

        stateHolder.onAcknowledgeErrorClicked()
        assertEquals(1, acknowledgeErrorCallCount)
    }

    // 6. Storage warning display
    @Test
    fun storageWarning_displayedWhenStorageThresholdExceeded() = runBlocking {
        // Drop available storage to 500 MB (below 1000MB low storage threshold)
        fakeStorageMonitor.availableBytes = 500L * 1024 * 1024
        stateHolder.refreshStorage()

        val state = stateHolder.uiState.value
        assertTrue(state.storageStatus.isLowStorage)
        assertFalse(state.storageStatus.isStorageCritical)

        // Drop available storage to 50 MB (critical)
        fakeStorageMonitor.availableBytes = 50L * 1024 * 1024
        stateHolder.refreshStorage()

        val criticalState = stateHolder.uiState.value
        assertTrue(criticalState.storageStatus.isStorageCritical)

        // Attempting to start in critical storage is rejected
        criticalStateHolderTest()
    }

    private fun criticalStateHolderTest() {
        stateHolder.onStartRecordingClicked()
        assertEquals(0, startActions.size)
        assertTrue(stateHolder.uiState.value.userFeedbackMessage?.contains("Storage critically low") == true)
    }

    // 7. State updates originating from the service rather than the screen
    @Test
    fun stateUpdates_originatingFromService_reflectedImmediatelyInUi() = runBlocking {
        // Notification action or background rotation triggers state change
        val session = createTestSession()
        val seg0 = VideoSegment("seg-0", session.id, 0, virtualTime)
        serviceStateFlow.value = RecordingState.Recording(session, seg0)
        delay(50)
        assertEquals(0, stateHolder.uiState.value.activeSegment?.sequenceNumber)

        // Service rotates segment
        val seg1 = VideoSegment("seg-1", session.id, 1, virtualTime + 180000)
        serviceStateFlow.value = RecordingState.RotatingSegment(session, seg0, 1)
        delay(50)
        assertTrue(stateHolder.uiState.value.isRotating)

        serviceStateFlow.value = RecordingState.Recording(session, seg1)
        delay(50)
        assertTrue(stateHolder.uiState.value.isRecording)
        assertEquals(1, stateHolder.uiState.value.activeSegment?.sequenceNumber)
    }

    // 8. Screen recreation during active recording
    @Test
    fun screenRecreation_duringActiveRecording_preservesSessionAndElapsedDuration() = runBlocking {
        val startTime = virtualTime - 120_000L // session started 2 minutes ago
        val session = createTestSession(startTime)
        val segment = VideoSegment("seg-0", session.id, 0, startTime)
        serviceStateFlow.value = RecordingState.Recording(session, segment)

        // Simulate activity destroyed and recreated (new state holder attached to same service flow)
        val recreatedStateHolder = MainRecordingStateHolder(
            serviceState = serviceStateFlow,
            storageMonitor = fakeStorageMonitor,
            coroutineScope = testScope,
            onStartAction = {},
            onStopAction = {},
            clock = { virtualTime }
        )
        delay(50)

        val state = recreatedStateHolder.uiState.value
        assertTrue(state.isRecording)
        assertEquals(session.id, state.activeSession?.id)
        assertEquals("02:00", state.formattedDuration())
    }

    // 9. Permission-denied behavior
    @Test
    fun permissionDenied_disablesStartControlAndShowsMessage() = runBlocking {
        stateHolder.setCameraPermission(false)

        val state = stateHolder.uiState.value
        assertFalse(state.hasCameraPermission)

        stateHolder.onStartRecordingClicked()
        assertEquals(0, startActions.size)
        assertTrue(stateHolder.uiState.value.userFeedbackMessage?.contains("Camera permission") == true)
    }

    // 10. Automatic recording becoming active while screen is open
    @Test
    fun autoRecording_becomingActiveWhileScreenIsOpen_synchronizesState() = runBlocking {
        // Power connects
        autoRecordingStateFlow.value = AutoRecordingState(
            isPowerConnected = true,
            powerSource = PowerSource.USB
        )
        delay(50)

        assertTrue(stateHolder.uiState.value.autoRecordingState.isPowerConnected)
        assertEquals(PowerSource.USB, stateHolder.uiState.value.autoRecordingState.powerSource)

        // Auto recording starts session via service
        val session = createTestSession(trigger = RecordingTrigger.POWER_CONNECTED)
        serviceStateFlow.value = RecordingState.Recording(session, VideoSegment("seg-0", session.id, 0, virtualTime))
        delay(50)

        val state = stateHolder.uiState.value
        assertTrue(state.isRecording)
        assertEquals(RecordingTrigger.POWER_CONNECTED, state.activeSession?.trigger)
    }

    private fun createTestSession(
        startTime: Long = virtualTime,
        trigger: RecordingTrigger = RecordingTrigger.MANUAL
    ): RecordingSession {
        return RecordingSession(
            id = UUID.randomUUID().toString(),
            startTimestampUtc = startTime,
            trigger = trigger,
            configuration = RecordingConfiguration()
        )
    }
}

class FakeStorageMonitor(
    var availableBytes: Long,
    var totalBytes: Long
) : StorageMonitor {
    override fun queryStorageStatus(): StorageStatus {
        return StorageStatus(
            availableBytes = availableBytes,
            totalBytes = totalBytes,
            isLowStorage = availableBytes < StorageMonitor.LOW_STORAGE_THRESHOLD_BYTES,
            isStorageCritical = availableBytes < StorageMonitor.CRITICAL_STORAGE_THRESHOLD_BYTES
        )
    }
}
