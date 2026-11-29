package com.chaskifood.app.feature.checkout.domain

import com.chaskifood.app.feature.cart.domain.CartCurrency
import com.chaskifood.app.feature.address.domain.model.AddressCoordinates

/** Cotización temporal del servidor; HU16 deberá volver a validar la entrega antes del pedido. */
data class DeliveryQuote(
    val distanceMeters: Double,
    val deliveryFeeMinor: Long,
    val currency: CartCurrency,
    val tariffVersion: String,
    val quotedAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
    val storeLocation: AddressCoordinates,
    val deliveryLocation: AddressCoordinates,
    /** Nullable solo para lectores de prueba/contratos HU15; el adaptador HTTP exige una referencia válida. */
    val quoteId: String? = null,
) {
    init {
        require(distanceMeters.isFinite() && distanceMeters >= 0.0)
        require(deliveryFeeMinor >= 0)
        require(tariffVersion.isNotBlank())
        require(quotedAtEpochMillis > 0 && expiresAtEpochMillis > quotedAtEpochMillis)
        require(storeLocation.isValid && deliveryLocation.isValid)
        require(quoteId == null || quoteId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
    }
}

/**
 * HU03 (alternativa A): contacto del comprador según su perfil, devuelto por foodApi junto a la cotización.
 * [profileDisplayName] null significa que se usa el nombre de Authentication (misma regla que createOrder);
 * [phone] null significa teléfono ausente, inválido o en formato antiguo: nunca se sustituye por el de Auth.
 */
data class QuotedBuyerContact(val profileDisplayName: String?, val phone: String?) {
    init {
        require(profileDisplayName == null || profileDisplayName.isNotBlank())
        require(phone == null || phone.matches(PROFILE_PHONE))
    }
    companion object { val PROFILE_PHONE = Regex("[+]519[0-9]{8}") }
}

enum class DeliveryQuoteFailure {
    SESSION_CHANGED, AUTHENTICATION_REQUIRED, ADDRESS_NOT_FOUND,
    STORE_UNAVAILABLE, BUSINESS_SUSPENDED, BUSINESS_NOT_APPROVED,
    OUTSIDE_COVERAGE, INVALID_LOCATION, NO_ROUTE, ROUTING_UNAVAILABLE,
    ROUTING_QUOTA_EXCEEDED, ROUTING_CONFIGURATION, ROUTING_INVALID_RESPONSE,
    INVALID_REQUEST, DATA_INCONSISTENT, SERVER_UNAVAILABLE,
    QUOTE_NOT_FOUND, QUOTE_EXPIRED, QUOTE_INCOMPATIBLE, QUOTE_VERSION_INVALID,
    MALFORMED_RESPONSE, CONNECTIVITY, TIMEOUT, HTTP_ERROR, CONFIGURATION,
}

sealed interface DeliveryQuoteResult {
    /** [buyer] es null solo en lectores de prueba; el adaptador HTTP siempre lo exige. */
    data class Quoted(val quote: DeliveryQuote, val buyer: QuotedBuyerContact? = null) : DeliveryQuoteResult
    data class Failed(val reason: DeliveryQuoteFailure) : DeliveryQuoteResult
}

/** Consulta puntual vinculada a la generación de sesión; nunca autoriza un pedido futuro. */
interface DeliveryQuoteReader {
    suspend fun quote(storeId: String, addressId: String, ownerUid: String,
                      sessionGeneration: Long): DeliveryQuoteResult
}
