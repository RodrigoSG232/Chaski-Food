package com.chaskifood.app.feature.dashboard.data

import com.chaskifood.app.core.access.data.SharedAccessContext
import com.chaskifood.app.core.access.domain.*
import com.chaskifood.app.feature.checkout.data.BuyerTokenSource
import com.chaskifood.app.feature.dashboard.domain.*
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import retrofit2.Response

internal class HttpDashboardRepository @Inject constructor(private val api:DashboardApi,
    private val tokens:BuyerTokenSource,private val access:SharedAccessContext,private val json:Json):DashboardRepository {
    private fun authorized(c:DashboardContext):Boolean {
        val state=access.currentState()
        val resolved=state.resolution as? AccessResolution.Resolved?:return false
        return state.serverRevision==c.revision && state.origin==c.origin && resolved.identity.session.uid==c.uid &&
            resolved.capabilities.grants.any { grant -> grant.capability==AccessCapability.READ_BUSINESS_METRICS &&
                when(val scope=grant.scope) {
                    is AccessScope.Business -> scope.businessId==c.businessId
                    is AccessScope.Store -> scope.businessId==c.businessId
                    else -> false
                } }
    }

    override suspend fun read(context:DashboardContext,view:DashboardView,days:Int,storeId:String?):DashboardResult {
        if(!authorized(context) || !tokens.isCurrent(context.uid,context.generation))return DashboardResult.Stale
        return try { withTimeoutOrNull(20_000) {
            val token="Bearer "+tokens.token(context.uid,context.generation)
            val response:Response<out Any> = when(view) {
                DashboardView.SALES -> api.sales(token,context.businessId,days,storeId)
                DashboardView.OPERATIONS -> api.operations(token,context.businessId,days,storeId)
                DashboardView.PRODUCTS -> api.products(token,context.businessId,days,storeId)
            }
            // Authorization is checked again after the network: a response for a revoked session is never shown.
            if(!authorized(context) || !tokens.isCurrent(context.uid,context.generation))return@withTimeoutOrNull DashboardResult.Stale
            when(response.code()) {
                200 -> DashboardResult.Loaded(mapView(requireNotNull(response.body()),context,days,storeId))
                401,403 -> DashboardResult.Denied
                503 -> when(errorCode(response)) {
                    "DASHBOARD_LIMIT_EXCEEDED" -> DashboardResult.LimitExceeded
                    "DATA_INCONSISTENT" -> DashboardResult.Inconsistent
                    else -> DashboardResult.Unavailable
                }
                else -> DashboardResult.Unavailable
            }
        }?:DashboardResult.Unavailable }catch(e:CancellationException){throw e}
        catch(_:IllegalArgumentException){DashboardResult.Inconsistent} // a response that breaks the contract invariants
        catch(_:Exception){DashboardResult.Unavailable}
    }

    private fun errorCode(response:Response<*>):String? =
        try { json.decodeFromString(DashboardErrorResponse.serializer(),response.errorBody()?.string().orEmpty()).error } catch(_:Exception){ null }
}

private val isoDate=Regex("\\d{4}-\\d{2}-\\d{2}")

/** Maps a v2 body after checking the contract invariants the backend guarantees; any violation → IllegalArgumentException. */
internal fun mapView(body:Any,context:DashboardContext,days:Int,storeId:String?):DashboardViewData {
    fun header(version:Int,viewName:String,expected:String,businessId:String,d:Int,store:String?,tz:String,currency:String,
               generated:Long,stores:List<DashboardStoreResponse>):DashboardHeader {
        require(version==2 && viewName==expected && businessId==context.businessId && d==days && store==storeId &&
            tz=="America/Lima" && currency=="PEN" && stores.map{it.storeId}.distinct().size==stores.size)
        return DashboardHeader(businessId,d,store,generated,stores.map{DashboardStore(it.storeId,it.name)})
    }
    fun timing(t:TimingResponse):Timing { require(t.measured in 0..t.eligible && (t.medianSeconds==null)==(t.measured==0) &&
        (t.medianSeconds?:0)>=0); return Timing(t.medianSeconds,t.measured,t.eligible) }
    fun rate(value:Double?)=require(value==null || value in 0.0..100.0)
    return when(body) {
        is SalesResponse -> {
            val h=header(body.contractVersion,body.view,"sales",body.businessId,body.days,body.storeId,body.timeZone,body.currency,
                body.generatedAtEpochMillis,body.stores)
            require(body.series.size==days && body.series.all{it.date.matches(isoDate)&&it.salesMinor>=0&&it.salesOrders>=0} &&
                body.series.sumOf{it.salesMinor}==body.salesMinor && body.series.sumOf{it.salesOrders}==body.salesOrders &&
                body.byStore.sumOf{it.salesMinor}==body.salesMinor && body.inReview.orders>=0 && body.inReview.subtotalMinor>=0 &&
                body.notCollected.orders>=0 && body.notCollected.subtotalMinor>=0 && body.unsuccessfulDeliveries>=0 &&
                (body.averageTicketMinor==null)==(body.salesOrders==0) && (body.salesOrders>0 || body.salesMinor==0L))
            SalesData(h,body.salesMinor,body.salesOrders,body.averageTicketMinor,body.series.map{SalesDay(it.date,it.salesMinor,it.salesOrders)},
                body.byStore.map{StoreSales(it.storeId,it.salesMinor,it.salesOrders)},
                OrdersAmount(body.inReview.orders,body.inReview.subtotalMinor),OrdersAmount(body.notCollected.orders,body.notCollected.subtotalMinor),
                body.unsuccessfulDeliveries)
        }
        is OperationsResponse -> {
            val h=header(body.contractVersion,body.view,"operations",body.businessId,body.days,body.storeId,body.timeZone,body.currency,
                body.generatedAtEpochMillis,body.stores)
            val d=body.decisions;val e=body.estimates;val del=body.deliveries
            require(d.accepted+d.rejected<=d.orders && d.cancelled in 0..d.orders && d.rejectionsByReason.sumOf{it.count}==d.rejected &&
                e.withinInitial in 0..e.compared && e.withinCurrent in 0..e.compared && del.success+del.unsuccessful==del.completed)
            rate(d.acceptanceRate);rate(del.unsuccessfulRate)
            OperationsData(h,Decisions(d.orders,d.accepted,d.rejected,d.cancelled,d.acceptanceRate,d.rejectionsByReason.map{RejectionCount(it.reason,it.count)}),
                timing(body.acceptanceTime),timing(body.preparationTime),EstimateCompliance(e.compared,e.withinInitial,e.withinCurrent),
                Deliveries(del.completed,del.success,del.unsuccessful,del.unsuccessfulRate),timing(body.pickupWait),timing(body.deliveryTime))
        }
        is ProductsResponse -> {
            val h=header(body.contractVersion,body.view,"products",body.businessId,body.days,body.storeId,body.timeZone,body.currency,
                body.generatedAtEpochMillis,body.stores)
            val lines=(body.topByUnits+body.topByAmount)
            require(body.topByUnits.size<=10 && body.topByAmount.size<=10 && lines.all{it.units>0&&it.amountMinor>=0} &&
                body.byCategory.sumOf{it.amountMinor}==body.salesMinor)
            fun p(it:ProductSalesResponse)=ProductSales(it.productId,it.name,it.categoryId,it.units,it.amountMinor)
            ProductsData(h,body.salesMinor,body.productsSold,body.topByUnits.map(::p),body.topByAmount.map(::p),
                body.byCategory.map{CategorySales(it.categoryId,it.name,it.units,it.amountMinor)})
        }
        else -> throw IllegalArgumentException("unexpected body")
    }
}
