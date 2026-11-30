package com.chaskifood.app.feature.auth.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SignUpErrorMessagesTest {
    @Test fun emailAlreadyInUseFromAndroidSdkIsSpecific() =
        assertEquals(SignUpErrorMessages.EMAIL_ALREADY_REGISTERED, SignUpErrorMessages.forCode("ERROR_EMAIL_ALREADY_IN_USE"))

    @Test fun emailAlreadyInUseFromWebFormatIsSpecific() {
        assertEquals(SignUpErrorMessages.EMAIL_ALREADY_REGISTERED, SignUpErrorMessages.forCode("auth/email-already-in-use"))
        assertEquals(SignUpErrorMessages.EMAIL_ALREADY_REGISTERED, SignUpErrorMessages.forCode("EMAIL_EXISTS"))
    }

    @Test fun otherKnownCodesHaveTheirOwnMessage() {
        assertEquals(SignUpErrorMessages.INVALID_EMAIL, SignUpErrorMessages.forCode("ERROR_INVALID_EMAIL"))
        assertEquals(SignUpErrorMessages.WEAK_PASSWORD, SignUpErrorMessages.forCode("ERROR_WEAK_PASSWORD"))
    }

    @Test fun unknownOrMissingCodeNeverLeaksTechnicalText() {
        assertEquals(SignUpErrorMessages.GENERIC, SignUpErrorMessages.forCode(null))
        assertEquals(SignUpErrorMessages.GENERIC, SignUpErrorMessages.forCode("ERROR_INTERNAL_ERROR"))
    }
}
