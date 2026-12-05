package com.chaskifood.app.feature.orderassistant.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.chaskifood.app.feature.cart.data.CartSession
import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantAnswer
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantOrder
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantMessage
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantRepository
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantRequest
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantUnavailable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OrderAssistantViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val models = ViewModelStore()

    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() { models.clear(); Dispatchers.resetMain() }

    private class Sessions : CartSessionSource {
        override val sessions = MutableStateFlow(CartSession("buyer", 1))
        override fun current() = sessions.value
    }

    private abstract class Repository : OrderAssistantRepository {
        override suspend fun loadHistory(orderId: String): List<OrderAssistantMessage> = emptyList()
        override suspend fun clearHistory(orderId: String) = Unit
    }

    @Test fun `retry keeps the request id and does not duplicate the user message`() = runTest {
        val requests = mutableListOf<OrderAssistantRequest>()
        val repository = object : Repository() {
            override suspend fun send(request: OrderAssistantRequest): OrderAssistantAnswer {
                requests += request
                if (requests.size == 1) throw OrderAssistantUnavailable("Sin conexión", retryable = true)
                return answer("PREPARING")
            }
        }
        val viewModel = viewModel(repository, Sessions())
        runCurrent()
        viewModel.send("¿Qué significa?"); runCurrent()
        assertTrue(viewModel.state.value.canRetry)
        viewModel.retry(); runCurrent()
        assertEquals(requests[0].requestId, requests[1].requestId)
        assertEquals(2, viewModel.state.value.messages.size)
        assertEquals("PREPARING", viewModel.state.value.orderStatus)
        assertNull(viewModel.state.value.error)
    }

    @Test fun `a session change clears messages and discards an old response`() = runTest {
        val gate = CompletableDeferred<OrderAssistantAnswer>()
        val repository = object : Repository() {
            override suspend fun send(request: OrderAssistantRequest) = gate.await()
        }
        val sessions = Sessions()
        val viewModel = viewModel(repository, sessions)
        runCurrent(); viewModel.send("Estado"); runCurrent()
        sessions.sessions.value = CartSession("other", 2); runCurrent()
        gate.complete(answer("PREPARING")); runCurrent()
        assertTrue(viewModel.state.value.messages.isEmpty())
        assertFalse(viewModel.state.value.sending)
    }

    @Test fun `invalid route never invokes the repository`() = runTest {
        var calls = 0
        val repository = object : Repository() {
            override suspend fun send(request: OrderAssistantRequest): OrderAssistantAnswer {
                calls++; return answer("PREPARING")
            }
        }
        val viewModel = OrderAssistantViewModel(repository, Sessions(), SavedStateHandle(mapOf("orderId" to "../other")))
            .also { models.put("invalid", it) }
        runCurrent(); viewModel.send("Estado"); runCurrent()
        assertEquals(0, calls)
        assertEquals("No se pudo identificar el pedido.", viewModel.state.value.error)
    }

    private fun viewModel(repository: OrderAssistantRepository, sessions: Sessions) =
        OrderAssistantViewModel(repository, sessions, SavedStateHandle(mapOf("orderId" to "order_123")))
            .also { models.put("vm", it) }

    private fun answer(status: String) = OrderAssistantAnswer(
        text = "Tu pedido está en preparación.",
        order = OrderAssistantOrder("order_123", status, 2_000),
        generatedAtEpochMillis = 3_000,
    )
}
