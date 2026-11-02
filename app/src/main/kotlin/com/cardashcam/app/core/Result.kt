package com.cardashcam.app.core

/**
 * Standard domain result wrapper to handle operations predictably
 * without throwing unhandled exceptions across architectural boundaries.
 */
sealed interface AppResult<out T> {
    data class Success<out T>(val data: T) : AppResult<T>
    data class Failure(val error: AppError) : AppResult<Nothing>
}

sealed interface AppError {
    val message: String

    data class PermissionDenied(override val message: String) : AppError
    data class StorageFull(override val message: String) : AppError
    data class StorageUnavailable(override val message: String) : AppError
    data class HardwareUnavailable(override val message: String) : AppError
    data class ConfigurationError(override val message: String) : AppError
    data class OperationCancelled(override val message: String) : AppError
    data class InvalidStateTransition(val fromState: String, val event: String = "") : AppError {
        override val message: String = if (event.isNotEmpty()) "Illegal state transition from $fromState with event $event" else fromState
    }
    data class StoragePolicyViolation(override val message: String) : AppError
    data class Unknown(override val message: String, val throwable: Throwable? = null) : AppError
}
