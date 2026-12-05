package com.chaskifood.app.feature.business.data.remote

import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path

/** F8: DTOs del contrato de foodApi para crear locales y cambiar su estado (serializado con la suspensión del negocio). */
@Serializable
data class OperatingHoursDto(val dayOfWeek: String, val openTime: String, val closeTime: String, val enabled: Boolean)
@Serializable
data class NewStoreDto(
    val name: String, val imageUrl: String, val address: String, val latitude: Double, val longitude: Double,
    val deliveryRadiusKm: Double, val phone: String, val status: String, val operatingHours: List<OperatingHoursDto>,
)
@Serializable
data class CreateStoreRequest(val operationId: String, val businessId: String, val storeId: String, val store: NewStoreDto)
@Serializable data class StoreStatusRequest(val operationId: String, val status: String)
@Serializable data class AdminStoreStatusRequest(val operationId: String, val status: String, val reason: String? = null)
@Serializable data class StoreLifecycleResponse(val storeId: String, val status: String, val changed: Boolean)

interface StoreLifecycleApi {
    @POST("stores")
    suspend fun create(@Header("Authorization") authorization: String, @Body request: CreateStoreRequest): Response<StoreLifecycleResponse>

    @POST("stores/{storeId}/status")
    suspend fun setStatus(@Header("Authorization") authorization: String, @Path("storeId") storeId: String,
        @Body request: StoreStatusRequest): Response<StoreLifecycleResponse>

    @POST("admin/stores/{storeId}/status")
    suspend fun setAdminStatus(@Header("Authorization") authorization: String, @Path("storeId") storeId: String,
        @Body request: AdminStoreStatusRequest): Response<StoreLifecycleResponse>
}
