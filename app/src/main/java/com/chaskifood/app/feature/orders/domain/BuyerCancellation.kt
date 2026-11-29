package com.chaskifood.app.feature.orders.domain

import com.chaskifood.app.feature.incidents.domain.IncidentReporter
import com.chaskifood.app.feature.incidents.domain.offeredTypes

/**
 * HU18: qué ofrece el detalle del pedido respecto a la cancelación. Solo PENDING_CONFIRMATION es cancelable
 * (el backend lo vuelve a comprobar). En cualquier otro estado se indica que ya no se puede cancelar y se
 * ofrece el flujo de HU26 únicamente cuando su propia matriz de elegibilidad ([offeredTypes]) lo permite.
 */
sealed interface BuyerCancellationOption {
    data object Cancellable : BuyerCancellationOption
    /** «Este pedido ya no se puede cancelar» + «Reportar un problema». */
    data object ReportInstead : BuyerCancellationOption
    /** Estado desconocido o sin incidencias permitidas: no se muestra nada. */
    data object None : BuyerCancellationOption
}

private val activeStatuses = setOf("PENDING_CONFIRMATION", "PREPARING", "READY_FOR_PICKUP", "IN_DELIVERY")

fun buyerCancellationOption(status: String, deliveryOutcome: String?): BuyerCancellationOption {
    if (status == "PENDING_CONFIRMATION") return BuyerCancellationOption.Cancellable
    // Activo no cancelable: el aviso siempre aplica; finalizado (o desconocido): solo si HU26 admite un reporte.
    if (status in activeStatuses) return BuyerCancellationOption.ReportInstead
    return if (offeredTypes(status, deliveryOutcome, IncidentReporter.Buyer).isNotEmpty())
        BuyerCancellationOption.ReportInstead else BuyerCancellationOption.None
}
