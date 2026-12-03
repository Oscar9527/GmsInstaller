package com.gms.installer.installer

import android.content.Intent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

sealed interface InstallEvent {
    sealed interface Launch : InstallEvent {
        val requestId: String
        val packageName: String
        val intent: Intent
    }

    data class LaunchApkInstaller(
        override val requestId: String,
        override val packageName: String,
        override val intent: Intent,
    ) : Launch

    data class NeedUserConfirmation(
        val sessionId: Int,
        override val packageName: String,
        val confirmIntent: Intent,
    ) : Launch {
        override val requestId = sessionRequestId(sessionId)
        override val intent get() = confirmIntent
    }

    data class Completed(
        val sessionId: Int,
        val success: Boolean,
        val statusCode: Int,
        val message: String,
        val receivedAtMs: Long,
    ) : InstallEvent
}

object InstallSessionBus {
    private val mutableLaunches = MutableStateFlow<Map<String, InstallEvent.Launch>>(emptyMap())
    val launches = mutableLaunches.asStateFlow()
    private val appResumedState = MutableStateFlow(false)
    val appResumed: StateFlow<Boolean> = appResumedState.asStateFlow()
    private val activityResults = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val sessions = ConcurrentHashMap<Int, CompletableDeferred<InstallEvent.Completed>>()

    fun setAppResumed(resumed: Boolean) {
        appResumedState.value = resumed
    }

    suspend fun awaitApkInstaller(event: InstallEvent.LaunchApkInstaller) {
        val result = CompletableDeferred<Unit>()
        activityResults[event.requestId] = result
        try {
            enqueue(event)
            result.await()
        } finally {
            activityResults.remove(event.requestId)
            claimLaunch(event.requestId)
        }
    }

    fun notifyActivityResult(requestId: String) {
        activityResults[requestId]?.complete(Unit)
    }

    fun notifyLaunchFailure(event: InstallEvent.Launch, error: Exception) {
        when (event) {
            is InstallEvent.LaunchApkInstaller -> activityResults[event.requestId]?.completeExceptionally(error)
            is InstallEvent.NeedUserConfirmation -> sessions[event.sessionId]?.completeExceptionally(error)
        }
    }

    fun trackSession(sessionId: Int): CompletableDeferred<InstallEvent.Completed> =
        CompletableDeferred<InstallEvent.Completed>().also { sessions[sessionId] = it }

    fun forgetSession(sessionId: Int) {
        sessions.remove(sessionId)
        claimLaunch(sessionRequestId(sessionId))
    }

    fun requestConfirmation(event: InstallEvent.NeedUserConfirmation) {
        val result = sessions[event.sessionId] ?: return
        if (result.isCompleted) return
        enqueue(event)
        if (result.isCompleted || sessions[event.sessionId] !== result) claimLaunch(event.requestId)
    }

    fun completeSession(event: InstallEvent.Completed) {
        sessions[event.sessionId]?.complete(event)
        claimLaunch(sessionRequestId(event.sessionId))
    }

    fun claimLaunch(requestId: String): InstallEvent.Launch? =
        mutableLaunches.getAndUpdate { it - requestId }[requestId]

    private fun enqueue(event: InstallEvent.Launch) {
        mutableLaunches.update { it + (event.requestId to event) }
    }
}

private fun sessionRequestId(sessionId: Int) = "session:$sessionId"
