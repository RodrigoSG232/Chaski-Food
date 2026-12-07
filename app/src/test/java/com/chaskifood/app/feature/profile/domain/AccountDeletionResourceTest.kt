package com.chaskifood.app.feature.profile.domain

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AccountDeletionResourceTest {
    @Test
    fun `account deletion resource is public HTTPS and contains no placeholder`() {
        val uri = URI(AccountDeletionResource.URL)

        assertEquals("https", uri.scheme)
        assertEquals("chaski-food-9adba.web.app", uri.host)
        assertEquals("/delete-account/", uri.path)
        assertFalse(AccountDeletionResource.URL.contains("PENDIENTE"))
        assertFalse(AccountDeletionResource.SUPPORT_EMAIL.contains("PENDIENTE"))
    }
}
