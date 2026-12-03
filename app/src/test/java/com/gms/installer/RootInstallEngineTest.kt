package com.gms.installer

import com.gms.installer.installer.hasPmSuccess
import com.gms.installer.installer.parseSessionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootInstallEngineTest {
    @Test fun extractsCreatedSessionIdFromCommandOutput() {
        assertEquals(12345, parseSessionId("su: starting shell\r\nSuccess: created install session [12345]\r\n"))
    }

    @Test fun rejectsMalformedAndFailedSessionOutput() {
        assertNull(parseSessionId("Failure [INSTALL_FAILED_INVALID_APK]"))
        assertNull(parseSessionId("Success: created install session [-1]"))
        assertNull(parseSessionId("Success: created install session [2147483648]"))
    }

    @Test fun recognizesPmWriteAndCommitSuccess() {
        assertTrue(hasPmSuccess("Success: streamed 24576 bytes"))
        assertTrue(hasPmSuccess("su: starting shell\nSuccess\n"))
        assertFalse(hasPmSuccess("Failure [Expected Success but got INSTALL_FAILED_VERSION_DOWNGRADE]"))
    }
}
