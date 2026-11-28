package com.chaskifood.app.feature.dashboard.domain

import com.chaskifood.app.core.access.domain.AccessProvenance

data class DashboardContext(val uid:String,val generation:Long,val businessId:String,val revision:Long,val origin:AccessProvenance)
data class DashboardStore(val storeId:String,val name:String)

/** HU28 (D-C1): the three differentiated dashboards, one backend view each (contractVersion 2). */
enum class DashboardView(val query:String) { SALES("sales"), OPERATIONS("operations"), PRODUCTS("products") }

/** Common header of every view: the authorized stores of the window, for the store filter. */
data class DashboardHeader(val businessId:String,val days:Int,val storeId:String?,val generatedAt:Long,val stores:List<DashboardStore>)

sealed interface DashboardViewData { val header:DashboardHeader }

data class SalesDay(val date:String,val salesMinor:Long,val salesOrders:Int)
data class StoreSales(val storeId:String,val salesMinor:Long,val salesOrders:Int)
data class OrdersAmount(val orders:Int,val subtotalMinor:Long)
/** D1: sale = COMPLETED + SUCCESS + PAID by subtotal; review / not collected / failed deliveries are shown apart. */
data class SalesData(override val header:DashboardHeader,val salesMinor:Long,val salesOrders:Int,val averageTicketMinor:Long?,
    val series:List<SalesDay>,val byStore:List<StoreSales>,val inReview:OrdersAmount,val notCollected:OrdersAmount,
    val unsuccessfulDeliveries:Int):DashboardViewData {
    /** Zero sales is different from "no data at all": other operations of the window are still meaningful. */
    val hasAnyActivity:Boolean get() = salesOrders>0 || inReview.orders>0 || notCollected.orders>0 || unsuccessfulDeliveries>0
}

/** Median in seconds over [measured] samples out of [eligible]; null median = no samples (never shown as 0 min). */
data class Timing(val medianSeconds:Long?,val measured:Int,val eligible:Int)
data class RejectionCount(val reason:String,val count:Int)
data class Decisions(val orders:Int,val accepted:Int,val rejected:Int,val cancelled:Int,val acceptanceRate:Double?,
    val rejectionsByReason:List<RejectionCount>)
data class EstimateCompliance(val compared:Int,val withinInitial:Int,val withinCurrent:Int)
data class Deliveries(val completed:Int,val success:Int,val unsuccessful:Int,val unsuccessfulRate:Double?)
/** D2: decisions/preparation over orders CREATED in the window; delivery over orders COMPLETED in it (both outcomes). */
data class OperationsData(override val header:DashboardHeader,val decisions:Decisions,val acceptanceTime:Timing,
    val preparationTime:Timing,val estimates:EstimateCompliance,val deliveries:Deliveries,val pickupWait:Timing,
    val deliveryTime:Timing):DashboardViewData

data class ProductSales(val productId:String,val name:String,val categoryId:String,val units:Int,val amountMinor:Long)
/** [name] null: the historical category of the sale no longer exists in the catalog (the sale is never reassigned). */
data class CategorySales(val categoryId:String,val name:String?,val units:Int,val amountMinor:Long)
/** D3: only orders with a sale; grouped by productId and by the categoryId stored in each order line. */
data class ProductsData(override val header:DashboardHeader,val salesMinor:Long,val productsSold:Int,
    val topByUnits:List<ProductSales>,val topByAmount:List<ProductSales>,val byCategory:List<CategorySales>):DashboardViewData

sealed interface DashboardResult {
    data class Loaded(val data:DashboardViewData):DashboardResult
    data object Denied:DashboardResult
    /** D-C4: the window has more orders than the safe query limit; nothing partial is shown. */
    data object LimitExceeded:DashboardResult
    /** Stored data breaks the dashboard rules; nothing partial is shown. */
    data object Inconsistent:DashboardResult
    data object Unavailable:DashboardResult
    data object Stale:DashboardResult
}
interface DashboardRepository {
    suspend fun read(context:DashboardContext,view:DashboardView,days:Int,storeId:String?):DashboardResult
}
