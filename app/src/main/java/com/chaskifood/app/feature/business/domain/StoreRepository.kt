package com.chaskifood.app.feature.business.domain

import com.chaskifood.app.core.common.ApiResult
import kotlinx.coroutines.flow.Flow

interface StoreRepository {
    fun getStoresByBusiness(businessId: String): Flow<ApiResult<List<BusinessStore>>>
    suspend fun createStore(store: BusinessStore): ApiResult<BusinessStore>
    /**
     * Guarda los datos descriptivos y, si cambió, el estado ACTIVE/INACTIVE. Si los datos se guardaron pero el estado no,
     * devuelve Failure con causa [StoreStatusNotApplied] (resultado parcial, no error general).
     */
    suspend fun updateStore(store: BusinessStore): ApiResult<BusinessStore>
    /** F8: solo el cambio ACTIVE/INACTIVE por foodApi; un fallo lleva causa [StoreStatusNotApplied]. */
    suspend fun setStoreStatus(storeId: String, status: StoreStatus): ApiResult<Unit>
    fun getManagersByBusiness(businessId: String): Flow<ApiResult<List<StoreManager>>>
    suspend fun assignManager(manager: StoreManager): ApiResult<StoreManager>
    suspend fun revokeManager(businessId: String, email: String): ApiResult<Unit>
    /**
     * D-C10: security revocation. Never blocked by waiting orders; returns how many orders still need the store's
     * attention (0..100, where 100 means "100 or more") so the owner can assign someone else.
     */
    suspend fun revokeManagerUrgently(businessId: String, email: String, reason: String): ApiResult<Int>
    fun getStoresForManager(managerEmailOrUid: String): Flow<ApiResult<List<BusinessStore>>>
    suspend fun updateOperationalStatus(storeId: String, status: OperationalStatus, pauseReason: String? = null): ApiResult<Unit>
    suspend fun updateOperatingHours(storeId: String, hours: List<DayOperatingHours>): ApiResult<Unit>
    suspend fun setAdministrativeStatus(storeId: String, status: StoreStatus, reason: String?): ApiResult<Unit>
}
