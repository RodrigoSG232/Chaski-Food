package com.chaskifood.app.feature.dashboardassistant.domain

import com.chaskifood.app.feature.dashboard.domain.DashboardContext
import kotlinx.coroutines.flow.Flow

internal data class AnalysisMessage(val id: String, val text: String, val fromUser: Boolean)

internal data class DashboardAnalysisRequest(
    val requestId: String,
    val context: DashboardContext,
    val days: Int,
    val storeId: String?,
    val text: String,
    val history: List<AnalysisMessage>,
) {
    init {
        require(days in setOf(7, 30, 90))
        require(text.isNotBlank() && text.length <= 1_000 && history.size <= 8)
    }
}

internal data class DashboardAnalysisAnswer(val text: String, val generatedAtEpochMillis: Long)

internal interface DashboardAnalysisRepository {
    suspend fun send(request: DashboardAnalysisRequest): DashboardAnalysisAnswer
}

/** Access belongs to this feature; it never grants capabilities or modifies the dashboard repository. */
internal interface DashboardAnalysisAccess {
    fun current(businessId: String, storeId: String?): DashboardContext?
    fun observe(businessId: String, storeId: String?): Flow<DashboardContext?>
}

internal class DashboardAnalysisUnavailable(
    message: String,
    val retryable: Boolean = false,
    val denied: Boolean = false,
) : Exception(message)
