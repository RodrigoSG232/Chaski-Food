package com.chaskifood.app.feature.checkout.domain

/** HU31: state of the automatic, read-only recovery of one uncertain purchase (shown next to the manual actions). */
enum class AutoRecovery {
    /** Will be consulted automatically (GET only) when there is connection. */
    SCHEDULED,
    /** The automatic attempts for this intent were used up; only the manual "Consultar ahora" remains. */
    EXHAUSTED,
}

interface CheckoutAutoRecovery {
    suspend fun status(intentId: String): AutoRecovery
}
