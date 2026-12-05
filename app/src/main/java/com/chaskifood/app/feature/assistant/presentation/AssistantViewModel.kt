package com.chaskifood.app.feature.assistant.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.feature.assistant.domain.*
import com.chaskifood.app.feature.address.domain.model.Address
import com.chaskifood.app.feature.address.domain.model.AddressBookState
import com.chaskifood.app.feature.address.domain.repository.AddressRepository
import com.chaskifood.app.feature.cart.data.CartSessionSource
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class AssistantUiState(val input: String = "", val messages: List<AssistantMessage> = emptyList(),
    val sending: Boolean = false, val error: String? = null, val canRetry: Boolean = false,
    val selectedAddress: Address? = null, val loadingAddress: Boolean = true, val addressError: String? = null)

@HiltViewModel
internal class AssistantViewModel @Inject constructor(
    private val repository: AssistantRepository, private val sessions: CartSessionSource,
    addresses: AddressRepository,
) : ViewModel() {
    private val mutable = MutableStateFlow(AssistantUiState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var pending: AssistantRequest? = null
    private var conversationGeneration = 0L
    private var session = sessions.current()
    init {
        viewModelScope.launch {
            combine(sessions.sessions, addresses.observeAddressBook()) { next, book -> next to book }.collect { (next, book) ->
                val selected = (book as? AddressBookState.Ready)?.book?.takeIf { it.ownerUid == next.uid }
                    ?.let { b -> b.addresses.firstOrNull { it.id == b.selectedAddressId } }
                val old = mutable.value.selectedAddress
                val changed = next != session || selected?.id != old?.id || selected?.updatedAtEpochMillis != old?.updatedAtEpochMillis
                if (changed) {
                    cancelPendingRequest()
                    // Conversation context must not carry suggestions from another account/address.
                    mutable.value = AssistantUiState()
                }
                session = next
                mutable.update { it.copy(selectedAddress = selected,
                    loadingAddress = book is AddressBookState.Loading ||
                        (book is AddressBookState.Ready && book.book.ownerUid != next.uid),
                    addressError = when {
                        next.uid == null -> "Inicia sesión para usar el asistente."
                        book is AddressBookState.Error && book.ownerUid == next.uid -> book.message
                        else -> null
                    }) }
            }
        }
    }
    fun input(text: String) { mutable.update { it.copy(input = text.take(1000)) } }
    fun newConversation() {
        cancelPendingRequest()
        mutable.update { it.copy(input = "", messages = emptyList(), sending = false, error = null, canRetry = false) }
    }
    private fun cancelPendingRequest() {
        conversationGeneration++
        job?.cancel(); job = null; pending = null
    }
    fun send(text: String = mutable.value.input) {
        val message = text.trim()
        if (message.isBlank() || mutable.value.sending) return
        val address = mutable.value.selectedAddress ?: return
        val request = AssistantRequest(UUID.randomUUID().toString(), message, mutable.value.messages.takeLast(8),
            address.id, address.updatedAtEpochMillis)
        pending = request
        mutable.update { it.copy(input = "", messages = it.messages + AssistantMessage(request.requestId, message, true)) }
        execute(request)
    }
    fun retry() { if (!mutable.value.sending) pending?.let(::execute) }
    private fun execute(request: AssistantRequest) {
        val expected = sessions.current()
        if (expected.uid == null || expected != session) {
            mutable.update { it.copy(error = "Inicia sesión para usar el asistente.", sending = false) }; return
        }
        if (!hasAddress(request)) return
        val expectedConversation = conversationGeneration
        mutable.update { it.copy(sending = true, error = null, canRetry = false) }
        job = viewModelScope.launch {
            try {
                val reply = repository.send(request)
                if (conversationGeneration != expectedConversation || !sessions.isCurrent(expected) || !hasAddress(request)) return@launch
                mutable.update { it.copy(sending = false, messages = (it.messages + AssistantMessage(
                    UUID.randomUUID().toString(), reply.text, false, reply.offers, reply.fromGemini, reply.stores)).takeLast(40)) }
                pending = null
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) {
                if (conversationGeneration == expectedConversation && sessions.isCurrent(expected) && hasAddress(request)) mutable.update { it.copy(sending = false, canRetry = (e as? AssistantUnavailable)?.retryable == true,
                    error = (e as? AssistantUnavailable)?.message ?: "No pudimos consultar el asistente.") }
            }
        }
    }
    private fun hasAddress(request: AssistantRequest): Boolean = mutable.value.selectedAddress?.let {
        it.id == request.addressId && it.updatedAtEpochMillis == request.addressVersion
    } == true
}
