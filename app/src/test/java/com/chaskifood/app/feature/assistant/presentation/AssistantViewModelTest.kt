package com.chaskifood.app.feature.assistant.presentation

import androidx.lifecycle.ViewModelStore
import com.chaskifood.app.feature.assistant.domain.*
import com.chaskifood.app.feature.cart.data.CartSession
import com.chaskifood.app.feature.cart.data.CartSessionSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AssistantViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val models = ViewModelStore()
    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() { models.clear(); Dispatchers.resetMain() }
    private class Sessions : CartSessionSource {
        override val sessions = MutableStateFlow(CartSession("buyer", 1))
        override fun current() = sessions.value
    }
    @Test fun `network retry preserves the request id to avoid duplicate paid calls`() = runTest {
        val requests = mutableListOf<AssistantRequest>()
        val repo = object : AssistantRepository {
            override suspend fun send(request: AssistantRequest): AssistantAnswer {
                requests += request
                if (requests.size == 1) throw AssistantUnavailable("Sin conexión", retryable = true)
                return AssistantAnswer("Una sugerencia.", emptyList(), true)
            }
        }
        val vm = AssistantViewModel(repo, Sessions()).also { models.put("vm", it) }
        vm.send("Pollo"); runCurrent(); vm.retry(); runCurrent()
        assertEquals(2, requests.size); assertEquals(requests[0].requestId, requests[1].requestId)
        assertEquals(2, vm.state.value.messages.size); assertNull(vm.state.value.error)
    }
    @Test fun `a session change clears the conversation and suppresses the previous reply`() = runTest {
        val gate = CompletableDeferred<AssistantAnswer>()
        val repo = object : AssistantRepository { override suspend fun send(request: AssistantRequest) = gate.await() }
        val sessions = Sessions()
        val vm = AssistantViewModel(repo, sessions).also { models.put("vm", it) }
        vm.send("Pollo"); runCurrent()
        sessions.sessions.value = CartSession("other", 2); runCurrent()
        gate.complete(AssistantAnswer("Respuesta vieja", emptyList(), true)); runCurrent()
        assertTrue(vm.state.value.messages.isEmpty()); assertFalse(vm.state.value.sending)
    }
}
