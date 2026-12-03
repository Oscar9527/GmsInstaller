package com.gms.installer

import android.content.Intent
import android.content.pm.PackageInstaller
import com.gms.installer.installer.InstallEvent
import com.gms.installer.installer.InstallSessionBus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class InstallSessionBusTest {
    @Test fun queuesApkLaunchAndWaitsForMatchingActivityResult() = runTest {
        val event = InstallEvent.LaunchApkInstaller("test-apk", "com.google.android.gsf", Intent())
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { InstallSessionBus.awaitApkInstaller(event) }

        assertEquals(event, InstallSessionBus.claimLaunch(event.requestId))
        assertNull(InstallSessionBus.claimLaunch(event.requestId))
        InstallSessionBus.notifyActivityResult("different-request")
        assertFalse(waiting.isCompleted)
        InstallSessionBus.notifyActivityResult(event.requestId)
        waiting.await()
    }

    @Test fun cancellingApkWaitRemovesUnlaunchedRequest() = runTest {
        val event = InstallEvent.LaunchApkInstaller("test-cancel", "com.google.android.gsf", Intent())
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { InstallSessionBus.awaitApkInstaller(event) }

        waiting.cancelAndJoin()

        assertNull(InstallSessionBus.claimLaunch(event.requestId))
    }

    @Test fun earlySessionCompletionIsRetainedAndRemovesPendingConfirmation() = runTest {
        val sessionId = 1234
        val result = InstallSessionBus.trackSession(sessionId)
        try {
            val confirmation = InstallEvent.NeedUserConfirmation(sessionId, "com.google.android.gms", Intent())
            val completed = InstallEvent.Completed(sessionId, false, PackageInstaller.STATUS_FAILURE_ABORTED, "aborted", 150L)
            InstallSessionBus.requestConfirmation(confirmation)
            InstallSessionBus.completeSession(completed)

            assertEquals(completed, result.await())
            assertNull(InstallSessionBus.claimLaunch(confirmation.requestId))
        } finally {
            InstallSessionBus.forgetSession(sessionId)
        }
    }
}
