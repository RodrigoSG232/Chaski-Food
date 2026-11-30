package com.chaskifood.app.feature.dashboard.data

import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Query

// HU28 v2 (D-C1): one response per view; the common header fields repeat in each one.
@Serializable internal data class DashboardStoreResponse(val storeId:String,val name:String)
@Serializable internal data class SalesDayResponse(val date:String,val salesMinor:Long,val salesOrders:Int)
@Serializable internal data class StoreSalesResponse(val storeId:String,val salesMinor:Long,val salesOrders:Int)
@Serializable internal data class OrdersAmountResponse(val orders:Int,val subtotalMinor:Long)
@Serializable internal data class SalesResponse(val contractVersion:Int,val view:String,val businessId:String,val days:Int,
    val storeId:String?,val generatedAtEpochMillis:Long,val timeZone:String,val currency:String,val stores:List<DashboardStoreResponse>,
    val salesMinor:Long,val salesOrders:Int,val averageTicketMinor:Long?,val series:List<SalesDayResponse>,
    val byStore:List<StoreSalesResponse>,val inReview:OrdersAmountResponse,val notCollected:OrdersAmountResponse,
    val unsuccessfulDeliveries:Int)

@Serializable internal data class TimingResponse(val medianSeconds:Long?,val measured:Int,val eligible:Int)
@Serializable internal data class RejectionResponse(val reason:String,val count:Int)
@Serializable internal data class DecisionsResponse(val orders:Int,val accepted:Int,val rejected:Int,val cancelled:Int,
    val acceptanceRate:Double?,val rejectionsByReason:List<RejectionResponse>)
@Serializable internal data class EstimatesResponse(val compared:Int,val withinInitial:Int,val withinCurrent:Int)
@Serializable internal data class DeliveriesResponse(val completed:Int,val success:Int,val unsuccessful:Int,val unsuccessfulRate:Double?)
@Serializable internal data class OperationsResponse(val contractVersion:Int,val view:String,val businessId:String,val days:Int,
    val storeId:String?,val generatedAtEpochMillis:Long,val timeZone:String,val currency:String,val stores:List<DashboardStoreResponse>,
    val decisions:DecisionsResponse,val acceptanceTime:TimingResponse,val preparationTime:TimingResponse,
    val estimates:EstimatesResponse,val deliveries:DeliveriesResponse,val pickupWait:TimingResponse,val deliveryTime:TimingResponse)

@Serializable internal data class ProductSalesResponse(val productId:String,val name:String,val categoryId:String,val units:Int,val amountMinor:Long)
@Serializable internal data class CategorySalesResponse(val categoryId:String,val name:String?,val units:Int,val amountMinor:Long)
@Serializable internal data class ProductsResponse(val contractVersion:Int,val view:String,val businessId:String,val days:Int,
    val storeId:String?,val generatedAtEpochMillis:Long,val timeZone:String,val currency:String,val stores:List<DashboardStoreResponse>,
    val salesMinor:Long,val productsSold:Int,val topByUnits:List<ProductSalesResponse>,val topByAmount:List<ProductSalesResponse>,
    val byCategory:List<CategorySalesResponse>)

@Serializable internal data class DashboardErrorResponse(val error:String)

internal interface DashboardApi {
    @GET("commercial/dashboard?view=sales")
    suspend fun sales(@Header("Authorization") authorization:String,@Query("businessId") businessId:String,
        @Query("days") days:Int,@Query("storeId") storeId:String?):Response<SalesResponse>
    @GET("commercial/dashboard?view=operations")
    suspend fun operations(@Header("Authorization") authorization:String,@Query("businessId") businessId:String,
        @Query("days") days:Int,@Query("storeId") storeId:String?):Response<OperationsResponse>
    @GET("commercial/dashboard?view=products")
    suspend fun products(@Header("Authorization") authorization:String,@Query("businessId") businessId:String,
        @Query("days") days:Int,@Query("storeId") storeId:String?):Response<ProductsResponse>
}
