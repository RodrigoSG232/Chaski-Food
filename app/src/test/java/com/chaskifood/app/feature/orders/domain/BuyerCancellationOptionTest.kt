package com.chaskifood.app.feature.orders.domain

import com.chaskifood.app.feature.orders.presentation.BuyerOrderDetailUiState
import com.chaskifood.app.feature.orders.presentation.BuyerOrderPreviewData
import org.junit.Assert.assertEquals
import org.junit.Test

class BuyerCancellationOptionTest {
    @Test fun onlyPendingConfirmationIsCancellable() {
        assertEquals(BuyerCancellationOption.Cancellable, buyerCancellationOption("PENDING_CONFIRMATION", null))
    }

    @Test fun activeButNotCancellableOffersReport() {
        listOf("PREPARING", "READY_FOR_PICKUP", "IN_DELIVERY").forEach {
            assertEquals(it, BuyerCancellationOption.ReportInstead, buyerCancellationOption(it, null))
        }
    }

    @Test fun finalizedOrdersFollowIncidentEligibility() {
        listOf("COMPLETED" to "SUCCESS", "COMPLETED" to "FAILED", "CANCELLED" to null, "REJECTED" to null).forEach { (status, outcome) ->
            assertEquals(status, BuyerCancellationOption.ReportInstead, buyerCancellationOption(status, outcome))
        }
        assertEquals(BuyerCancellationOption.None, buyerCancellationOption("UNKNOWN_STATUS", null))
    }

    @Test fun uiStateWithoutDetailShowsNothing() {
        assertEquals(BuyerCancellationOption.None, BuyerOrderDetailUiState(loading = false).cancellationOption)
    }

    @Test fun uiStateDerivesTheOptionFromTheLoadedOrder() {
        val preparing = BuyerOrderDetailUiState(loading = false, detail = BuyerOrderPreviewData.preparingDetail)
        assertEquals(BuyerCancellationOption.ReportInstead, preparing.cancellationOption)
    }
}
