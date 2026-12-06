package com.chaskifood.app.feature.dashboardassistant.data

import com.chaskifood.app.core.access.data.SharedAccessContext
import com.chaskifood.app.core.access.domain.AccessCapability
import com.chaskifood.app.core.access.domain.AccessResolution
import com.chaskifood.app.core.access.domain.AccessScope
import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.chaskifood.app.feature.dashboard.domain.DashboardContext
import com.chaskifood.app.feature.dashboardassistant.domain.DashboardAnalysisAccess
import javax.inject.Inject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

internal class SharedDashboardAnalysisAccess @Inject constructor(
    private val access: SharedAccessContext,
    private val sessions: CartSessionSource,
) : DashboardAnalysisAccess {
    override fun current(businessId: String, storeId: String?): DashboardContext? {
        val session = sessions.current()
        val uid = session.uid ?: return null
        val state = access.currentState()
        val resolved = state.resolution as? AccessResolution.Resolved ?: return null
        val revision = state.serverRevision ?: return null
        if (resolved.identity.session.uid != uid || state.origin.session != resolved.identity.session) return null
        val permitted = resolved.capabilities.grants.any { grant ->
            grant.capability == AccessCapability.READ_BUSINESS_METRICS && when (val scope = grant.scope) {
                is AccessScope.Business -> scope.businessId == businessId
                is AccessScope.Store -> scope.businessId == businessId && (storeId == null || scope.storeId == storeId)
                else -> false
            }
        }
        return if (permitted) DashboardContext(uid, session.generation, businessId, revision, state.origin) else null
    }

    override fun observe(businessId: String, storeId: String?) =
        combine(access.states, sessions.sessions) { _, _ -> current(businessId, storeId) }.distinctUntilChanged()
}
