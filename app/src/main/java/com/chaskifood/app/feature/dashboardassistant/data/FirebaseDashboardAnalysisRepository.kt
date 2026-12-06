package com.chaskifood.app.feature.dashboardassistant.data

import com.chaskifood.app.feature.dashboardassistant.domain.*
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

internal class FirebaseDashboardAnalysisRepository @Inject constructor(
    private val functions: FirebaseFunctions,
    private val access: DashboardAnalysisAccess,
) : DashboardAnalysisRepository {
    override suspend fun send(request: DashboardAnalysisRequest): DashboardAnalysisAnswer {
        if (access.current(request.context.businessId, request.storeId) != request.context) {
            throw DashboardAnalysisUnavailable("La autorización cambió. Vuelve al dashboard.", denied = true)
        }
        try {
            val response = withTimeoutOrNull(50_000) {
                functions.getHttpsCallable("foodDashboardAssistant").call(mapOf(
                    "requestId" to request.requestId, "businessId" to request.context.businessId,
                    "days" to request.days, "storeId" to request.storeId, "body" to request.text,
                    "history" to request.history.map { mapOf("role" to if (it.fromUser) "user" else "assistant", "text" to it.text) },
                )).await()
            } ?: throw DashboardAnalysisUnavailable("La consulta tardó demasiado. Puedes reintentar.", retryable = true)
            if (access.current(request.context.businessId, request.storeId) != request.context) {
                throw DashboardAnalysisUnavailable("La autorización cambió. Vuelve al dashboard.", denied = true)
            }
            return mapDashboardAnalysis(response.data, request)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: DashboardAnalysisUnavailable) {
            throw error
        } catch (error: FirebaseFunctionsException) {
            val reason = (error.details as? Map<*, *>)?.get("code")
            val message = when (error.code) {
                FirebaseFunctionsException.Code.UNAUTHENTICATED -> "Vuelve a iniciar sesión para consultar tus indicadores."
                FirebaseFunctionsException.Code.PERMISSION_DENIED -> "Ya no tienes acceso a estos indicadores."
                FirebaseFunctionsException.Code.NOT_FOUND -> "El asistente comercial aún no está publicado."
                FirebaseFunctionsException.Code.FAILED_PRECONDITION -> when (reason) {
                    "DASHBOARD_LIMIT_EXCEEDED" -> "Hay demasiados pedidos. Vuelve al dashboard y selecciona menos días o un local."
                    "DATA_INCONSISTENT" -> "Los indicadores contienen datos inconsistentes y no se pueden analizar."
                    "SCOPE_CHANGED" -> "La autorización cambió. Vuelve al dashboard."
                    else -> "El asistente comercial todavía no está activado."
                }
                FirebaseFunctionsException.Code.RESOURCE_EXHAUSTED -> "El asistente está ocupado. Inténtalo nuevamente."
                FirebaseFunctionsException.Code.ALREADY_EXISTS -> "Envía una nueva pregunta para continuar."
                else -> "No pudimos analizar los indicadores. Inténtalo nuevamente."
            }
            throw DashboardAnalysisUnavailable(message,
                retryable = error.code in setOf(FirebaseFunctionsException.Code.UNAVAILABLE,
                    FirebaseFunctionsException.Code.INTERNAL, FirebaseFunctionsException.Code.DEADLINE_EXCEEDED,
                    FirebaseFunctionsException.Code.RESOURCE_EXHAUSTED),
                denied = reason == "SCOPE_CHANGED" || error.code in setOf(FirebaseFunctionsException.Code.UNAUTHENTICATED,
                    FirebaseFunctionsException.Code.PERMISSION_DENIED))
        } catch (_: Exception) {
            throw DashboardAnalysisUnavailable("No pudimos conectar con el asistente comercial.", retryable = true)
        }
    }
}

internal fun mapDashboardAnalysis(raw: Any?, request: DashboardAnalysisRequest): DashboardAnalysisAnswer {
    val data = raw as? Map<*, *> ?: error("Invalid dashboard analysis")
    require(data.keys == setOf("contractVersion", "answer", "businessId", "days", "storeId", "generatedAtEpochMillis"))
    fun integer(key: String): Long {
        val value = data[key] as? Number ?: error("Missing $key")
        require(value.toDouble().isFinite() && value.toDouble() == value.toLong().toDouble())
        return value.toLong()
    }
    require(integer("contractVersion") == 1L && integer("days") == request.days.toLong())
    require(data["businessId"] == request.context.businessId && data["storeId"] == request.storeId)
    val text = (data["answer"] as? String)?.takeIf { it.isNotBlank() && it.length <= 2500 } ?: error("Invalid answer")
    val generatedAt = integer("generatedAtEpochMillis")
    require(generatedAt > 0)
    return DashboardAnalysisAnswer(text.trim(), generatedAt)
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class DashboardAnalysisDataModule {
    @Binds abstract fun repository(implementation: FirebaseDashboardAnalysisRepository): DashboardAnalysisRepository
    @Binds abstract fun access(implementation: SharedDashboardAnalysisAccess): DashboardAnalysisAccess
}
