package com.chaskifood.app.feature.assistant.presentation

import androidx.lifecycle.ViewModelStore
import com.chaskifood.app.feature.assistant.domain.*
import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.feature.address.domain.model.*
import com.chaskifood.app.feature.address.domain.repository.AddressRepository
import com.chaskifood.app.feature.cart.data.CartSession
import com.chaskifood.app.feature.cart.data.CartSessionSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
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
    private class Addresses : AddressRepository {
        private val home = Address("home", "Casa", "Dirección guardada", AddressCoordinates(-12.05, -77.03), "", "", 1, 2)
        val books = MutableStateFlow<AddressBookState>(AddressBookState.Ready(AddressBook("buyer",
            listOf(home, home.copy(id = "work", label = "Trabajo")), "work", "home")))
        override fun observeAddressBook() = books
        override suspend fun createAddress(draft: AddressDraft, operationId: String): ApiResult<Address> = error("unused")
        override suspend fun updateAddress(addressId: String, draft: AddressDraft, operationId: String): ApiResult<Address> = error("unused")
        override suspend fun deleteAddress(addressId: String, replacementDefaultAddressId: String?, operationId: String): ApiResult<Unit> = error("unused")
        override suspend fun setDefaultAddress(addressId: String, operationId: String): ApiResult<Unit> = error("unused")
        override suspend fun selectAddress(addressId: String): ApiResult<Unit> = error("unused")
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
        val vm = AssistantViewModel(repo, Sessions(), Addresses()).also { models.put("vm", it) }
        runCurrent()
        vm.send("Pollo"); runCurrent(); vm.retry(); runCurrent()
        assertEquals(2, requests.size); assertEquals(requests[0].requestId, requests[1].requestId)
        assertEquals("home", requests[0].addressId); assertEquals(2L, requests[0].addressVersion)
        assertEquals(2, vm.state.value.messages.size); assertNull(vm.state.value.error)
    }
    @Test fun `a session change clears the conversation and suppresses the previous reply`() = runTest {
        val gate = CompletableDeferred<AssistantAnswer>()
        val repo = object : AssistantRepository { override suspend fun send(request: AssistantRequest) = gate.await() }
        val sessions = Sessions()
        val vm = AssistantViewModel(repo, sessions, Addresses()).also { models.put("vm", it) }
        runCurrent()
        vm.send("Pollo"); runCurrent()
        sessions.sessions.value = CartSession("other", 2); runCurrent()
        gate.complete(AssistantAnswer("Respuesta vieja", emptyList(), true)); runCurrent()
        assertTrue(vm.state.value.messages.isEmpty()); assertFalse(vm.state.value.sending)
    }
    @Test fun `changing the selected address discards old replies and the next send uses the new context`() = runTest {
        val first = CompletableDeferred<AssistantAnswer>()
        val requests = mutableListOf<AssistantRequest>()
        val repo = object : AssistantRepository {
            override suspend fun send(request: AssistantRequest): AssistantAnswer {
                requests += request
                return if (requests.size == 1) first.await() else AssistantAnswer("Locales de la nueva dirección", emptyList(), true)
            }
        }
        val addresses = Addresses()
        val vm = AssistantViewModel(repo, Sessions(), addresses).also { models.put("vm", it) }
        runCurrent(); vm.send("Locales abiertos"); runCurrent()
        val book = (addresses.books.value as AddressBookState.Ready).book
        addresses.books.value = AddressBookState.Ready(book.copy(selectedAddressId = "work")); runCurrent()
        first.complete(AssistantAnswer("Respuesta vieja", emptyList(), true)); runCurrent()
        assertTrue(vm.state.value.messages.isEmpty()); assertFalse(vm.state.value.sending)
        vm.send("Locales abiertos"); runCurrent()
        assertEquals("work", requests.last().addressId); assertTrue(requests.last().history.isEmpty())
        assertEquals("Locales de la nueva dirección", vm.state.value.messages.last().text)
    }
    @Test fun `new conversation clears messages draft errors and retry while preserving the selected address`() = runTest {
        val requests = mutableListOf<AssistantRequest>()
        val repo = object : AssistantRepository {
            override suspend fun send(request: AssistantRequest): AssistantAnswer {
                requests += request
                if (requests.size == 2) throw AssistantUnavailable("Sin conexión", retryable = true)
                return AssistantAnswer("Una sugerencia", listOf(AssistantOffer("store", "product", "Local", "Plato", 2000)), true)
            }
        }
        val vm = AssistantViewModel(repo, Sessions(), Addresses()).also { models.put("vm", it) }
        runCurrent(); vm.send("Pollo"); runCurrent(); vm.send("Otra opción"); runCurrent()
        val address = vm.state.value.selectedAddress
        assertTrue(vm.state.value.canRetry)
        vm.input("Borrador"); vm.newConversation(); vm.retry(); runCurrent()
        assertTrue(vm.state.value.messages.isEmpty()); assertEquals("", vm.state.value.input)
        assertNull(vm.state.value.error); assertFalse(vm.state.value.canRetry); assertFalse(vm.state.value.sending)
        assertEquals(address, vm.state.value.selectedAddress); assertFalse(vm.state.value.loadingAddress)
        assertEquals(2, requests.size)
        vm.send("Locales abiertos"); runCurrent()
        assertTrue(requests.last().history.isEmpty()); assertNotEquals(requests[1].requestId, requests.last().requestId)
        assertEquals("home", requests.last().addressId)
    }
    @Test fun `a late response from a cleared conversation cannot overwrite the new conversation`() = runTest {
        val first = CompletableDeferred<AssistantAnswer>()
        val requests = mutableListOf<AssistantRequest>()
        val repo = object : AssistantRepository {
            override suspend fun send(request: AssistantRequest): AssistantAnswer {
                requests += request
                return if (requests.size == 1) withContext(NonCancellable) { first.await() }
                    else AssistantAnswer("Respuesta nueva", emptyList(), true)
            }
        }
        val vm = AssistantViewModel(repo, Sessions(), Addresses()).also { models.put("vm", it) }
        runCurrent(); vm.send("Consulta anterior"); runCurrent()
        vm.newConversation(); vm.send("Consulta nueva"); runCurrent()
        first.complete(AssistantAnswer("Respuesta anterior", emptyList(), true)); runCurrent()
        assertEquals(listOf("Consulta nueva", "Respuesta nueva"), vm.state.value.messages.map { it.text })
        assertFalse(vm.state.value.sending); assertNull(vm.state.value.error)
        assertTrue(requests.last().history.isEmpty())
    }
}
