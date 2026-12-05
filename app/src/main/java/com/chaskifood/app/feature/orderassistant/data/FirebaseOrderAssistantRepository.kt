package com.chaskifood.app.feature.orderassistant.data

import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantAnswer
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantMessage
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantOrder
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantRepository
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantRequest
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantUnavailable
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

internal class FirebaseOrderAssistantRepository @Inject constructor(
    private val functions: FirebaseFunctions,
    private val sessions: CartSessionSource,
) : OrderAssistantRepository {
    override suspend fun send(request: OrderAssistantRequest): OrderAssistantAnswer {
        val opened = sessions.current()
        if (opened.uid == null) throw OrderAssistantUnavailable("Inicia sesión para consultar tu pedido.")
        try {
            val result = withTimeoutOrNull(40_000) {
                functions.getHttpsCallable("foodOrderAssistant").call(mapOf(
                    "requestId" to request.requestId,
                    "orderId" to request.orderId,
                    "body" to request.text,
                    "history" to request.history.takeLast(8).map {
                        mapOf("role" to if (it.fromUser) "user" else "assistant", "text" to it.text.take(1_500))
                    },
                )).await()
            } ?: throw OrderAssistantUnavailable("La consulta tardó demasiado. Puedes reintentar.", retryable = true)
            if (!sessions.isCurrent(opened)) {
                throw OrderAssistantUnavailable("La sesión cambió. Vuelve a abrir el pedido.")
            }
            return mapOrderAssistantReply(result.data, request.orderId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: OrderAssistantUnavailable) {
            throw error
        } catch (error: FirebaseFunctionsException) {
            throw OrderAssistantUnavailable(messageFor(error), retryable = error.code in setOf(
                FirebaseFunctionsException.Code.DEADLINE_EXCEEDED,
                FirebaseFunctionsException.Code.INTERNAL,
                FirebaseFunctionsException.Code.UNAVAILABLE,
            ))
        } catch (_: Exception) {
            throw OrderAssistantUnavailable("No pudimos conectar con el asistente de pedidos.", retryable = true)
        }
    }

    override suspend fun loadHistory(orderId: String): List<OrderAssistantMessage> =
        mapOrderAssistantHistory(callHistory(orderId, "LIST"), orderId)

    override suspend fun clearHistory(orderId: String) {
        val data = callHistory(orderId, "CLEAR") as? Map<*, *>
            ?: throw OrderAssistantUnavailable("No pudimos borrar la conversación.", retryable = true)
        if ((data["contractVersion"] as? Number)?.toInt() != 1 || data["orderId"] != orderId ||
            (data["exchanges"] as? List<*>)?.isNotEmpty() != false) {
            throw OrderAssistantUnavailable("No pudimos confirmar que la conversación fue borrada.", retryable = true)
        }
    }

    private suspend fun callHistory(orderId: String, action: String): Any? {
        val opened = sessions.current()
        if (opened.uid == null) throw OrderAssistantUnavailable("Inicia sesión para consultar tu pedido.")
        try {
            val result = withTimeoutOrNull(25_000) {
                functions.getHttpsCallable("foodOrderAssistantHistory").call(mapOf(
                    "action" to action,
                    "orderId" to orderId,
                )).await()
            } ?: throw OrderAssistantUnavailable("La operación tardó demasiado. Puedes reintentar.", retryable = true)
            if (!sessions.isCurrent(opened)) {
                throw OrderAssistantUnavailable("La sesión cambió. Vuelve a abrir el pedido.")
            }
            return result.data
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: OrderAssistantUnavailable) {
            throw error
        } catch (error: FirebaseFunctionsException) {
            throw OrderAssistantUnavailable(messageFor(error), retryable = error.code in setOf(
                FirebaseFunctionsException.Code.DEADLINE_EXCEEDED,
                FirebaseFunctionsException.Code.INTERNAL,
                FirebaseFunctionsException.Code.UNAVAILABLE,
            ))
        } catch (_: Exception) {
            throw OrderAssistantUnavailable("No pudimos consultar el historial del asistente.", retryable = true)
        }
    }

    private fun messageFor(error: FirebaseFunctionsException): String = when (error.code) {
        FirebaseFunctionsException.Code.UNAUTHENTICATED -> "Inicia sesión nuevamente para consultar tu pedido."
        FirebaseFunctionsException.Code.NOT_FOUND -> "No se encontró este pedido o el asistente aún no está publicado."
        FirebaseFunctionsException.Code.PERMISSION_DENIED -> "No tienes acceso a este pedido."
        FirebaseFunctionsException.Code.FAILED_PRECONDITION -> "El asistente de pedidos todavía no está activado."
        FirebaseFunctionsException.Code.ALREADY_EXISTS -> "Esta consulta ya fue utilizada con otros datos."
        else -> "El asistente de pedidos no pudo responder. Inténtalo nuevamente."
    }
}

internal fun mapOrderAssistantReply(raw: Any?, expectedOrderId: String): OrderAssistantAnswer {
    val data = raw as? Map<*, *> ?: error("Invalid order assistant response")
    require((data["contractVersion"] as? Number)?.toInt() == 1)
    val answer = (data["answer"] as? String)?.takeIf { it.isNotBlank() && it.length <= 1_500 }
        ?: error("Missing order assistant answer")
    val rawOrder = data["order"] as? Map<*, *> ?: error("Missing order assistant order")
    val orderId = rawOrder["orderId"] as? String ?: error("Missing order id")
    require(orderId == expectedOrderId)
    val status = (rawOrder["status"] as? String)?.takeIf { it.isNotBlank() && it.length <= 40 }
        ?: error("Missing order status")
    val updatedAt = exactPositiveLong(rawOrder["updatedAtEpochMillis"])
    val generatedAt = exactPositiveLong(data["generatedAtEpochMillis"])
    return OrderAssistantAnswer(answer.trim(), OrderAssistantOrder(orderId, status, updatedAt), generatedAt)
}

internal fun mapOrderAssistantHistory(raw: Any?, expectedOrderId: String): List<OrderAssistantMessage> {
    val data = raw as? Map<*, *> ?: error("Invalid order assistant history")
    require((data["contractVersion"] as? Number)?.toInt() == 1)
    require(data["orderId"] == expectedOrderId)
    val exchanges = data["exchanges"] as? List<*> ?: error("Missing order assistant exchanges")
    require(exchanges.size <= 20)
    val requestIds = mutableSetOf<String>()
    return exchanges.flatMap { rawExchange ->
        val exchange = rawExchange as? Map<*, *> ?: error("Invalid order assistant exchange")
        val requestId = (exchange["requestId"] as? String)?.takeIf {
            it.isNotBlank() && it.length <= 128 && requestIds.add(it)
        } ?: error("Invalid request id")
        val question = (exchange["question"] as? String)?.takeIf { it.isNotBlank() && it.length <= 1_000 }
            ?: error("Invalid question")
        val answer = (exchange["answer"] as? String)?.takeIf { it.isNotBlank() && it.length <= 1_500 }
            ?: error("Invalid answer")
        exactPositiveLong(exchange["createdAtEpochMillis"])
        listOf(
            OrderAssistantMessage("$requestId:user", question.trim(), fromUser = true),
            OrderAssistantMessage("$requestId:assistant", answer.trim(), fromUser = false),
        )
    }
}

private fun exactPositiveLong(value: Any?): Long {
    val number = value as? Number ?: error("Missing timestamp")
    val double = number.toDouble()
    require(double.isFinite() && double > 0 && double == number.toLong().toDouble())
    return number.toLong()
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class OrderAssistantDataModule {
    @Binds abstract fun repository(implementation: FirebaseOrderAssistantRepository): OrderAssistantRepository
}
