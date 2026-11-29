package com.chaskifood.app.feature.checkout.data

import com.chaskifood.app.feature.cart.data.*
import com.chaskifood.app.feature.checkout.domain.QuotedBuyerContact
import com.google.firebase.auth.FirebaseAuth
import javax.inject.Inject
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

internal data class CheckoutBuyerSnapshot(val name: String, val phone: String?)
/** HU03 (alternativa A): nombre y teléfono provienen del contacto de perfil que foodApi devolvió en la cotización;
 * Auth solo aporta el nombre cuando el perfil no lo tiene (misma regla que createOrder). El teléfono nunca cae a Auth.
 * foodApi compara nuevamente contra el perfil y rechaza divergencias de consentimiento (REVIEW_REQUIRED). */
internal class CheckoutBuyerSnapshotSource @Inject constructor(
    private val auth: FirebaseAuth, private val sessions: CartSessionSource,
) {
    suspend fun read(uid: String, generation: Long, contact: QuotedBuyerContact?): CheckoutBuyerSnapshot {
        val session = CartSession(uid, generation)
        require(sessions.isCurrent(session))
        val user = requireNotNull(auth.currentUser?.takeIf { it.uid == uid })
        check(withTimeoutOrNull(10_000) { user.reload().await(); true } == true)
        require(sessions.isCurrent(session))
        val name = contact?.profileDisplayName ?: user.displayName?.takeIf { it.isNotBlank() }
        return CheckoutBuyerSnapshot(requireNotNull(name), contact?.phone)
    }
}
