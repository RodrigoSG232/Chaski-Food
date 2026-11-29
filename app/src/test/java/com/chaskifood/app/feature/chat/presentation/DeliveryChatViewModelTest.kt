package com.chaskifood.app.feature.chat.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.chaskifood.app.core.network.NetworkStatus
import com.chaskifood.app.feature.chat.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** HU25: send states, explicit retry with the same id, limit, closing without history and reassignment isolation. */
@OptIn(ExperimentalCoroutinesApi::class)
class DeliveryChatViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() { store.clear(); Dispatchers.resetMain() }

    private class Repo : DeliveryChatRepository {
        var availability: ChatAvailability = ChatAvailability.Open("chat-1", "Repartidor")
        var sendResult: ChatResult<ChatMessage> = ChatResult.Unavailable
        val sent = mutableListOf<Pair<String, String>>()
        val snapshots = mutableMapOf<String, MutableStateFlow<ChatSnapshot?>>()
        var availabilityCalls = 0
        val sentChats = mutableListOf<String>()
        val denied = mutableSetOf<String>()
        var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        override suspend fun availability(orderId: String): ChatResult<ChatAvailability> {
            availabilityCalls++; gate?.await(); return ChatResult.Ok(availability)
        }
        override suspend fun send(orderId: String, chatId: String, clientMessageId: String, text: String): ChatResult<ChatMessage> {
            sent += clientMessageId to text; sentChats += chatId; return sendResult
        }
        override fun observe(chatId: String, limit: Int): Flow<ChatSnapshot> =
            if (chatId in denied) kotlinx.coroutines.flow.flow { throw ChatAccessLost() } else snapshots.getOrPut(chatId) { MutableStateFlow(ChatSnapshot("OPEN", null, emptyList(), false)) }.filterNotNull()
    }
    private val online = MutableStateFlow(true)
    private fun model(repo: Repo) = DeliveryChatViewModel(repo, SavedStateHandle(mapOf("orderId" to "o".repeat(64))),
        object : NetworkStatus { override val online = this@DeliveryChatViewModelTest.online }).also { store.put("vm", it) }

    @Test fun `offline nothing is sent, an unknown result retries with the same id and the listener confirms it`() = runTest {
        val repo = Repo(); val vm = model(repo); runCurrent()
        online.value = false; runCurrent(); vm.edit("Hola"); vm.send(); runCurrent()
        assertTrue(repo.sent.isEmpty()); assertEquals(SendState.OFFLINE, vm.state.value.outgoing.single().state)
        online.value = true; runCurrent(); val id = vm.state.value.outgoing.single().clientMessageId
        vm.retry(id); runCurrent()
        assertEquals(SendState.UNCERTAIN, vm.state.value.outgoing.single().state)
        vm.retry(id); runCurrent(); assertEquals(setOf(id to "Hola"), repo.sent.toSet())
        repo.snapshots["chat-1"]!!.value = ChatSnapshot("OPEN", null, listOf(ChatMessage("BUYER_$id", 1, true, "Hola", 1)), false); runCurrent()
        assertTrue(vm.state.value.outgoing.isEmpty()) // confirmed by the server listener, shown as "Enviado"
    }

    @Test fun `the limit disables sending and a closed chat shows no previous messages`() = runTest {
        val repo = Repo().apply { sendResult = ChatResult.Refused("CHAT_LIMIT_REACHED") }; val vm = model(repo); runCurrent()
        repo.snapshots["chat-1"]!!.value = ChatSnapshot("OPEN", null, listOf(ChatMessage("RIDER_1", 1, false, "Llego", 1)), false); runCurrent()
        vm.edit("Gracias"); vm.send(); runCurrent()
        assertTrue(vm.state.value.limitReached)
        repo.snapshots["chat-1"]!!.value = ChatSnapshot("CLOSED", "DELIVERY_FINISHED", listOf(ChatMessage("RIDER_1", 1, false, "Llego", 1)), false); runCurrent()
        assertEquals(ChatScreenState.Closed("DELIVERY_FINISHED"), vm.state.value.screen)
    }

    @Test fun `a reassignment opens a new conversation without carrying pending sends of the old one`() = runTest {
        val repo = Repo(); val vm = model(repo); runCurrent()
        vm.edit("Mensaje viejo"); vm.send(); runCurrent()
        repo.snapshots["chat-1"]!!.value = ChatSnapshot("CLOSED", "RIDER_RELEASED", emptyList(), false); runCurrent()
        repo.availability = ChatAvailability.Open("chat-2", "Otro"); vm.refresh(); runCurrent()
        val screen = vm.state.value.screen as ChatScreenState.Open
        assertEquals("Otro", screen.riderName); assertTrue(vm.state.value.outgoing.isEmpty())
    }

    @Test fun `D-B7 messages stay in memory offline and a reconnection revalidates before sending again`() = runTest {
        val repo = Repo(); val vm = model(repo); runCurrent()
        repo.snapshots["chat-1"]!!.value = ChatSnapshot("OPEN", null, listOf(ChatMessage("RIDER_1", 1, false, "Llego", 1)), false); runCurrent()
        online.value = false; runCurrent()
        assertEquals(1, (vm.state.value.screen as ChatScreenState.Open).messages.size) // kept in memory, "Sin conexión"
        val calls = repo.availabilityCalls
        repo.gate = kotlinx.coroutines.CompletableDeferred()
        online.value = true; runCurrent()
        assertEquals(calls + 1, repo.availabilityCalls); assertTrue(vm.state.value.revalidating)
        vm.edit("Hola"); vm.send(); runCurrent()
        assertTrue(repo.sent.isEmpty()) // no sending until the backend confirms the context
        repo.availability = ChatAvailability.Closed("chat-1", "RIDER_RELEASED"); repo.gate!!.complete(Unit); runCurrent()
        assertEquals(ChatScreenState.Closed("RIDER_RELEASED"), vm.state.value.screen)
        assertTrue(!vm.state.value.revalidating)
    }

    @Test fun `every send and retry is bound to the conversation it was written in`() = runTest {
        val repo = Repo(); val vm = model(repo); runCurrent()
        vm.edit("Hola"); vm.send(); runCurrent()
        repo.sendResult = ChatResult.Refused("CHAT_CHANGED")
        vm.retry(vm.state.value.outgoing.single().clientMessageId); runCurrent()
        assertEquals(listOf("chat-1", "chat-1"), repo.sentChats)
        assertEquals(SendState.REJECTED, vm.state.value.outgoing.single().state)
    }

    @Test fun `PERMISSION_DENIED of the listener is a loss of authorization, not a network error`() = runTest {
        val repo = Repo().apply { denied += "chat-1" }; val vm = model(repo); runCurrent()
        assertEquals(ChatScreenState.AccessLost, vm.state.value.screen) // same conversation is not reopened in a loop
        repo.availability = ChatAvailability.Open("chat-2", "Otro"); vm.refresh(); runCurrent()
        assertEquals("Otro", (vm.state.value.screen as ChatScreenState.Open).riderName)
    }
}
