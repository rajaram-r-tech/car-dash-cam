package com.cardashcam.app.power

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.contracts.RecordingController
import com.cardashcam.app.domain.contracts.RecordingMetadataRepository
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.domain.power.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.UUID

class AutoRecordingPolicyTest {

    private lateinit var fakeDetector: FakeChargingStateDetector
    private lateinit var fakePrefs: FakeAutoRecordingPreferences
    private lateinit var fakePermissionChecker: FakeCameraStartPermissionChecker
    private lateinit var fakeScheduler: TestGracePeriodScheduler
    private lateinit var fakeController: FakeRecordingController
    private lateinit var coordinator: AutoRecordingCoordinator
    private val testScope = CoroutineScope(Dispatchers.Default)

    @Before
    fun setUp() {
        fakeDetector = FakeChargingStateDetector(initialStatus = ChargingStatus(isConnected = false, powerSource = PowerSource.NONE))
        fakePrefs = FakeAutoRecordingPreferences(isAutoRecordingEnabled = true, disconnectGracePeriodSeconds = 30)
        fakePermissionChecker = FakeCameraStartPermissionChecker(isAppInForeground = true, hasCameraPermission = true)
        fakeScheduler = TestGracePeriodScheduler()
        fakeController = FakeRecordingController()

        coordinator = AutoRecordingCoordinator(
            chargingDetector = fakeDetector,
            recordingController = fakeController,
            preferences = fakePrefs,
            permissionChecker = fakePermissionChecker,
            scheduler = fakeScheduler,
            coroutineScope = testScope
        )
    }

    @After
    fun tearDown() {
        coordinator.stop()
        testScope.cancel()
    }

    // 1. Power connection starts recording when enabled and permitted
    @Test
    fun powerConnection_startsRecording_whenEnabledAndPermitted() = runBlocking {
        coordinator.start()

        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50) // allow flow processing

        assertEquals(1, fakeController.startRecordingCalls.size)
        assertEquals(RecordingTrigger.POWER_CONNECTED, fakeController.startRecordingCalls[0])
        assertTrue(fakeController.state.value is RecordingState.Recording)
        assertNull(coordinator.state.value.lastBlockedReason)
    }

    // 2. Power connection does not duplicate an active session
    @Test
    fun powerConnection_doesNotDuplicateActiveSession() = runBlocking {
        coordinator.start()

        // 1st connection starts recording
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)
        assertEquals(1, fakeController.startRecordingCalls.size)

        // 2nd redundant connection event (e.g. switch to USB or duplicate broadcast)
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.USB)
        delay(50)

        // Still only 1 start call
        assertEquals(1, fakeController.startRecordingCalls.size)
    }

    // 3. Power disconnection starts the grace period
    @Test
    fun powerDisconnection_startsGracePeriod() = runBlocking {
        coordinator.start()
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)

        // Now disconnect power
        fakeDetector.emitStatus(isConnected = false, powerSource = PowerSource.NONE)
        delay(50)

        // Recording should NOT be stopped immediately
        assertEquals(0, fakeController.stopRecordingCalls.size)
        assertTrue(coordinator.state.value.isGracePeriodActive)
        assertEquals(30, coordinator.state.value.gracePeriodRemainingSeconds)
        assertEquals(1, fakeScheduler.scheduledTasks.size)
        assertEquals(30_000L, fakeScheduler.scheduledTasks[0].delayMillis)
    }

    // 4. Reconnection cancels the pending stop
    @Test
    fun reconnection_cancelsPendingStop() = runBlocking {
        coordinator.start()
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)

        // Disconnect -> starts grace period
        fakeDetector.emitStatus(isConnected = false, powerSource = PowerSource.NONE)
        delay(50)
        assertTrue(coordinator.state.value.isGracePeriodActive)
        val graceTask = fakeScheduler.scheduledTasks[0]
        assertFalse(graceTask.isCancelled)

        // Reconnect before grace period expires
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)

        // Task should be cancelled and grace period inactive
        assertTrue(graceTask.isCancelled)
        assertFalse(coordinator.state.value.isGracePeriodActive)
        assertEquals(0, fakeController.stopRecordingCalls.size)
        assertTrue(fakeController.state.value is RecordingState.Recording)
    }

    // 5. Grace-period expiry stops recording when power remains disconnected
    @Test
    fun gracePeriodExpiry_stopsRecording_whenPowerRemainsDisconnected() = runBlocking {
        coordinator.start()
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)

        // Disconnect
        fakeDetector.emitStatus(isConnected = false, powerSource = PowerSource.NONE)
        delay(50)
        assertEquals(1, fakeScheduler.scheduledTasks.size)

        // Trigger scheduler task (virtual time expiry)
        fakeScheduler.triggerPendingTasks()
        delay(50)

        assertEquals(1, fakeController.stopRecordingCalls.size)
        assertEquals(StopReason.POWER_DISCONNECTED, fakeController.stopRecordingCalls[0])
        assertFalse(coordinator.state.value.isGracePeriodActive)
    }

    // 6. A stale timer cannot stop a newer session
    @Test
    fun staleTimer_cannotStopNewerSession() = runBlocking {
        coordinator.start()
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)

        val oldSessionId = fakeController.activeSession?.id

        // Disconnect -> starts grace period
        fakeDetector.emitStatus(isConnected = false, powerSource = PowerSource.NONE)
        delay(50)
        val oldTask = fakeScheduler.scheduledTasks[0]

        // Old session manually stopped and a completely new session started
        fakeController.stopRecording(StopReason.USER_REQUESTED)
        fakeController.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        val newSessionId = fakeController.activeSession?.id
        assertNotEquals(oldSessionId, newSessionId)

        // Now suppose oldTask somehow executes:
        oldTask.execute()
        delay(50)

        // The newer session must NOT have been stopped by the stale timer
        assertEquals(1, fakeController.stopRecordingCalls.size) // Only the manual stop from above
        assertTrue(fakeController.state.value is RecordingState.Recording)
        assertEquals(newSessionId, fakeController.activeSession?.id)
    }

    // 7. Auto-recording disabled prevents automatic starts
    @Test
    fun autoRecordingDisabled_preventsAutomaticStarts() = runBlocking {
        fakePrefs.isAutoRecordingEnabled = false
        coordinator.start()

        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)

        assertEquals(0, fakeController.startRecordingCalls.size)
        assertEquals(BlockedStartReason.AutoRecordingDisabled, coordinator.state.value.lastBlockedReason)
    }

    // 8. Manual stop does not trigger an immediate restart
    @Test
    fun manualStop_doesNotTriggerImmediateRestart_untilPowerCycle() = runBlocking {
        coordinator.start()
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)
        assertEquals(1, fakeController.startRecordingCalls.size)

        // User explicitly commands manual stop while power is still connected
        coordinator.onUserManualStop()
        delay(50)

        assertEquals(1, fakeController.stopRecordingCalls.size)
        assertEquals(StopReason.USER_REQUESTED, fakeController.stopRecordingCalls[0])
        assertTrue(coordinator.state.value.isManualOverrideActive)
        assertEquals(BlockedStartReason.ManualOverrideActive, coordinator.state.value.lastBlockedReason)

        // Redundant power connected broadcast must NOT re-trigger recording
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)
        assertEquals(1, fakeController.startRecordingCalls.size) // still 1

        // Power disconnects...
        fakeDetector.emitStatus(isConnected = false, powerSource = PowerSource.NONE)
        delay(50)

        // ...and reconnects (a new power session/drive!)
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)

        // Manual override cleared, new recording initiated
        assertFalse(coordinator.state.value.isManualOverrideActive)
        assertEquals(2, fakeController.startRecordingCalls.size)
    }

    // 9. Duplicate or out-of-order events are handled safely
    @Test
    fun duplicateOrOutOfOrderEvents_areHandledSafely() = runBlocking {
        coordinator.start()

        // Rapid duplicate connect events
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.USB)
        delay(50)

        assertEquals(1, fakeController.startRecordingCalls.size)
        assertEquals(PowerSource.USB, coordinator.state.value.powerSource)
    }

    // 10. Startup blocked by platform restrictions is reported accurately
    @Test
    fun startupBlocked_byPlatformRestrictions_reportedAccurately() = runBlocking {
        fakePermissionChecker.isAppInForeground = false // App in background on Android 11+
        coordinator.start()

        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)

        // Should not start recording and should report AppInBackground
        assertEquals(0, fakeController.startRecordingCalls.size)
        assertEquals(BlockedStartReason.AppInBackground, coordinator.state.value.lastBlockedReason)

        // Now simulate permission missing
        fakePermissionChecker.isAppInForeground = true
        fakePermissionChecker.hasCameraPermission = false
        fakeDetector.emitStatus(isConnected = false, powerSource = PowerSource.NONE)
        delay(50)
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)

        assertEquals(0, fakeController.startRecordingCalls.size)
        assertEquals(BlockedStartReason.CameraPermissionDenied, coordinator.state.value.lastBlockedReason)
    }

    // 11. Process recreation reconciles the latest power state
    @Test
    fun processRecreation_reconcilesLatestPowerState() = runBlocking {
        // Phone is already plugged in when process starts
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)

        // Coordinator starts up
        coordinator.start()
        delay(50)

        // Immediately reconciles and starts recording!
        assertEquals(1, fakeController.startRecordingCalls.size)
        assertEquals(RecordingTrigger.POWER_CONNECTED, fakeController.startRecordingCalls[0])
    }

    // 12. Recording failure does not create an uncontrolled retry loop
    @Test
    fun recordingFailure_doesNotCreateUncontrolledRetryLoop() = runBlocking {
        coordinator.start()

        // Inject failure into controller
        fakeController.simulateFailureOnNextStart = true

        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(100)

        assertEquals(1, fakeController.startRecordingCalls.size)
        assertTrue(fakeController.state.value is RecordingState.Error)
        assertTrue(coordinator.state.value.lastBlockedReason is BlockedStartReason.EngineInErrorState)

        // Wait a bit to ensure it doesn't loop and retry startRecording endlessly
        delay(150)
        assertEquals(1, fakeController.startRecordingCalls.size)
    }

    // Bonus: Immediate stop if grace period configured to 0
    @Test
    fun zeroGracePeriod_stopsImmediatelyOnDisconnect() = runBlocking {
        fakePrefs.disconnectGracePeriodSeconds = 0
        coordinator.start()

        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)
        assertEquals(1, fakeController.startRecordingCalls.size)

        fakeDetector.emitStatus(isConnected = false, powerSource = PowerSource.NONE)
        delay(50)

        assertEquals(1, fakeController.stopRecordingCalls.size)
        assertEquals(StopReason.POWER_DISCONNECTED, fakeController.stopRecordingCalls[0])
        assertFalse(coordinator.state.value.isGracePeriodActive)
    }
}

// --- Test Doubles ---

class FakeChargingStateDetector(
    initialStatus: ChargingStatus
) : ChargingStateDetector {
    private val _status = MutableStateFlow(initialStatus)
    override val chargingStatus: StateFlow<ChargingStatus> = _status.asStateFlow()

    var startMonitoringCalled = false
    var stopMonitoringCalled = false

    fun emitStatus(isConnected: Boolean, powerSource: PowerSource = PowerSource.AC) {
        _status.value = ChargingStatus(isConnected, powerSource, System.currentTimeMillis())
    }

    override fun queryCurrentStatus(): ChargingStatus = _status.value

    override fun startMonitoring() {
        startMonitoringCalled = true
    }

    override fun stopMonitoring() {
        stopMonitoringCalled = true
    }
}

class FakeAutoRecordingPreferences(
    override var isAutoRecordingEnabled: Boolean = true,
    override var disconnectGracePeriodSeconds: Int = 30,
    override var isManualStopOverrideActive: Boolean = false
) : AutoRecordingPreferences

class FakeCameraStartPermissionChecker(
    override var isAppInForeground: Boolean = true,
    override var hasCameraPermission: Boolean = true
) : CameraStartPermissionChecker {
    override fun canStartRecording(): Boolean = getBlockedReason() == null

    override fun getBlockedReason(): BlockedStartReason? {
        if (!hasCameraPermission) return BlockedStartReason.CameraPermissionDenied
        if (!isAppInForeground) return BlockedStartReason.AppInBackground
        return null
    }
}

class TestGracePeriodScheduler : GracePeriodScheduler {
    val scheduledTasks = mutableListOf<TestScheduledTask>()

    override fun schedule(delayMillis: Long, action: suspend () -> Unit): CancellableTask {
        val task = TestScheduledTask(delayMillis, action)
        scheduledTasks.add(task)
        return task
    }

    suspend fun triggerPendingTasks() {
        val tasksToRun = scheduledTasks.filter { !it.isCancelled }
        for (task in tasksToRun) {
            task.execute()
        }
    }
}

class TestScheduledTask(
    val delayMillis: Long,
    val action: suspend () -> Unit
) : CancellableTask {
    override var isCancelled: Boolean = false
        private set

    override fun cancel() {
        isCancelled = true
    }

    suspend fun execute() {
        if (!isCancelled) {
            action()
        }
    }
}

class FakeRecordingController : RecordingController {
    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    override val state: StateFlow<RecordingState> = _state.asStateFlow()

    private var _activeSession: RecordingSession? = null
    override val activeSession: RecordingSession?
        get() = _activeSession

    val startRecordingCalls = mutableListOf<RecordingTrigger>()
    val stopRecordingCalls = mutableListOf<StopReason>()
    var simulateFailureOnNextStart = false

    override suspend fun startRecording(
        trigger: RecordingTrigger,
        configuration: RecordingConfiguration
    ): AppResult<RecordingSession> {
        startRecordingCalls.add(trigger)
        if (simulateFailureOnNextStart) {
            val error = RecordingError.CameraUnavailable("Camera hardware busy")
            _state.value = RecordingState.Error(null, error, isRecoverable = false)
            return AppResult.Failure(AppError.HardwareUnavailable("Camera hardware busy"))
        }

        val session = RecordingSession(
            id = UUID.randomUUID().toString(),
            startTimestampUtc = System.currentTimeMillis(),
            trigger = trigger,
            configuration = configuration
        )
        _activeSession = session
        val seg = VideoSegment(
            id = "seg-1",
            sessionId = session.id,
            sequenceNumber = 0,
            startTimestampUtc = System.currentTimeMillis()
        )
        _state.value = RecordingState.Recording(session, seg)
        return AppResult.Success(session)
    }

    override suspend fun stopRecording(reason: StopReason): AppResult<Unit> {
        stopRecordingCalls.add(reason)
        _activeSession = null
        _state.value = RecordingState.Idle
        return AppResult.Success(Unit)
    }

    override suspend fun rotateSegment(): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun protectActiveSegment(): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun handlePipelineEvent(event: RecordingEvent): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun acknowledgeError(): AppResult<Unit> {
        _state.value = RecordingState.Idle
        return AppResult.Success(Unit)
    }
}
