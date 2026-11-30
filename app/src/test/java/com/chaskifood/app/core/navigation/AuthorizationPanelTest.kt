package com.chaskifood.app.core.navigation

import com.chaskifood.app.core.access.data.AccessCheckProblem
import com.chaskifood.app.core.access.data.AccessContextPhase
import com.chaskifood.app.core.access.data.AccessContextState
import com.chaskifood.app.core.access.domain.AccessProvenance
import com.chaskifood.app.core.access.domain.AccessResolution
import com.chaskifood.app.feature.business.domain.StoreManager
import com.chaskifood.app.feature.business.domain.storesLeftUncovered
import org.junit.Assert.assertEquals
import org.junit.Test

class AuthorizationPanelTest {
    private fun state(problem: AccessCheckProblem?) =
        AccessContextState(AccessProvenance(null, 1, 1), AccessResolution.SignedOut, problem = problem, phase = AccessContextPhase.ERROR)

    @Test fun `email verification required has its own panel instead of a generic temporary error`() {
        assertEquals(AuthorizationPanel.EMAIL_VERIFICATION, authorizationPanel(state(AccessCheckProblem.EMAIL_VERIFICATION_REQUIRED)))
        assertEquals(AuthorizationPanel.RECONCILIATION, authorizationPanel(state(AccessCheckProblem.RECONCILIATION_REQUIRED)))
        assertEquals(AuthorizationPanel.TEMPORARY_ERROR, authorizationPanel(state(AccessCheckProblem.UNAVAILABLE)))
    }

    @Test fun `only stores without another VERIFIED manager are reported, and a pending invitation never warns`() {
        val maria = StoreManager("m", "b", "maria@x.pe", assignedStoreIds = listOf("centro", "norte"), verified = true)
        val ana = StoreManager("a", "b", "ana@x.pe", assignedStoreIds = listOf("centro"), verified = true)
        val luis = StoreManager("l", "b", "luis@x.pe", assignedStoreIds = listOf("norte"), verified = false)
        val all = listOf(maria, ana, luis)
        assertEquals(listOf("norte"), storesLeftUncovered(maria, all, maria.assignedStoreIds)) // luis is only invited
        assertEquals(emptyList<String>(), storesLeftUncovered(maria, all, listOf("centro")))      // ana keeps centro
        assertEquals(emptyList<String>(), storesLeftUncovered(luis, all, luis.assignedStoreIds))  // pending: nothing changes
    }
}
