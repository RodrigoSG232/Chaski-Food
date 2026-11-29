package com.chaskifood.app.core.firebase

import com.chaskifood.app.core.firebase.FirestoreCachePolicy.Mode
import org.junit.Assert.assertEquals
import org.junit.Test

/** D-D2: the legacy disk cache is cleared only when no pending write of a session can be lost. */
class FirestoreCachePolicyTest {
    private fun decide(cleared: Boolean = false, fresh: Boolean = false, clean: Boolean = false, signedIn: Boolean = false) =
        FirestoreCachePolicy.decide(cleared, fresh, clean, signedIn)

    @Test fun `once cleared every start uses the memory cache, signed in or not`() {
        assertEquals(Mode.MEMORY, decide(cleared = true))
        assertEquals(Mode.MEMORY, decide(cleared = true, signedIn = true))
    }

    @Test fun `fresh install or clean sign-out without session clears the legacy cache`() {
        assertEquals(Mode.MEMORY_AFTER_LEGACY_CLEAR, decide(fresh = true))
        assertEquals(Mode.MEMORY_AFTER_LEGACY_CLEAR, decide(clean = true))
    }

    @Test fun `a signed-in session or an unconfirmed sign-out keeps the legacy cache so pending writes are not lost`() {
        assertEquals(Mode.LEGACY_PERSISTENT, decide(signedIn = true))
        assertEquals(Mode.LEGACY_PERSISTENT, decide(clean = true, signedIn = true))
        assertEquals(Mode.LEGACY_PERSISTENT, decide(fresh = true, signedIn = true))
        assertEquals(Mode.LEGACY_PERSISTENT, decide()) // upgrade without a confirmed clean sign-out
    }
}
