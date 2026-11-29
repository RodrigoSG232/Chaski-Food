package com.chaskifood.app.core.firebase

import org.junit.Assert.assertEquals
import org.junit.Test

class FirebaseErrorMessagesTest {
    private val fallback = "Error al registrar el local."

    @Test fun firestoreCodesMapToSpanish() {
        assertEquals(FirebaseErrorMessages.PERMISSION, FirebaseErrorMessages.forCode("PERMISSION_DENIED", fallback))
        assertEquals(FirebaseErrorMessages.NETWORK, FirebaseErrorMessages.forCode("UNAVAILABLE", fallback))
        assertEquals(FirebaseErrorMessages.SESSION, FirebaseErrorMessages.forCode("UNAUTHENTICATED", fallback))
    }

    @Test fun authCodesInSdkAndWebFormat() {
        assertEquals(FirebaseErrorMessages.NETWORK, FirebaseErrorMessages.forCode("ERROR_NETWORK_REQUEST_FAILED", fallback))
        assertEquals(FirebaseErrorMessages.NETWORK, FirebaseErrorMessages.forCode("auth/network-request-failed", fallback))
        assertEquals(FirebaseErrorMessages.SESSION, FirebaseErrorMessages.forCode("ERROR_REQUIRES_RECENT_LOGIN", fallback))
    }

    @Test fun unknownOrMissingCodeUsesTheOperationMessageNeverTechnicalText() {
        assertEquals(fallback, FirebaseErrorMessages.forCode("INTERNAL", fallback))
        assertEquals(fallback, FirebaseErrorMessages.forCode(null, fallback))
        assertEquals(fallback, FirebaseErrorMessages.userMessage(RuntimeException("PERMISSION_DENIED: Missing or insufficient permissions."), fallback))
    }
}
