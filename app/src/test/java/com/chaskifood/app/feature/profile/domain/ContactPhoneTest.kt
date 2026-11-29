package com.chaskifood.app.feature.profile.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactPhoneTest {
    private fun valid(raw: String) = ContactPhone.parse(raw) as ContactPhoneInput.Valid

    @Test fun nationalAndPrefixedFormsNormalizeToE164() {
        listOf("987654321", "987 654 321", "+51 987 654 321", "+51987654321", "0051 987-654-321", "51987654321", "(+51) 987.654.321")
            .forEach { assertEquals(it, "+51987654321", valid(it).e164) }
    }

    @Test fun emptyMeansRemoveThePhone() {
        assertEquals(null, valid("").e164)
        assertEquals(null, valid("   ").e164)
    }

    @Test fun rejectsNonMobileWrongLengthOrLetters() {
        listOf("887654321", "98765432", "9876543210", "+52 987654321", "98765432a", "+51 1 2345678", "+5198765432")
            .forEach { assertTrue(it, ContactPhone.parse(it) is ContactPhoneInput.Invalid) }
    }

    @Test fun displayFormatsStoredValueAndKeepsUnexpectedOnes() {
        assertEquals("+51 987 654 321", ContactPhone.display("+51987654321"))
        assertEquals("", ContactPhone.display(null))
        assertEquals("01 234 5678", ContactPhone.display("01 234 5678"))
    }
}
