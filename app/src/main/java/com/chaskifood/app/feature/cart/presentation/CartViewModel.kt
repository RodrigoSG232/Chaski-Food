package com.chaskifood.app.feature.cart.presentation

import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.feature.catalog.domain.CatalogRepository
import com.chaskifood.app.feature.cart.domain.AddToCartRejectionReason
import com.chaskifood.app.feature.cart.domain.Cart
import com.chaskifood.app.feature.cart.domain.CartChangeRejectionReason
import com.chaskifood.app.feature.cart.domain.CartOperationResult
import com.chaskifood.app.feature.cart.domain.CartProductSnapshot
import com.chaskifood.app.feature.cart.domain.CartRepository
import com.chaskifood.app.feature.cart.domain.CartState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class CartViewModel @Inject constructor(
    private val repository: CartRepository,
    private val catalog: CatalogRepository,
) : ViewModel() {
    private val _uiState = MutableStateFlow(CartUiState())
    val uiState: StateFlow<CartUiState> = _uiState.asStateFlow()

    private var observation: Job? = null
    private var operationJob: Job? = null
    private var imageObservation: Job? = null
    private var contextVersion = 0L
    private var nextMessageId = 0L
    private var confirmationFeedbackKey: String? = null

    init {
        observeCart()
    }

    /** Reuses catalog images for existing carts too; only the cart screen starts this listener. */
    @MainThread
    fun startImages() {
        if (imageObservation?.isActive == true) return
        imageObservation = viewModelScope.launch {
            uiState.map { state ->
                state.cart?.businessId?.let { ImageContext(contextVersion, state.cart!!.ownerUid, it) }
            }.distinctUntilChanged().collectLatest { expected ->
                _uiState.value = _uiState.value.copy(productImages = emptyMap())
                if (expected == null) return@collectLatest
                try {
                    catalog.getProducts(expected.businessId).collect { result ->
                        currentCoroutineContext().ensureActive()
                        if (isCurrentImageContext(expected)) {
                            val images = (result as? ApiResult.Success)?.data.orEmpty()
                                .filter { it.businessId == expected.businessId && !it.imageUrl.isNullOrBlank() }
                                .associate { it.id to it.imageUrl!!.trim() }
                            _uiState.value = _uiState.value.copy(productImages = images)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (isCurrentImageContext(expected))
                        _uiState.value = _uiState.value.copy(productImages = emptyMap())
                }
            }
        }
    }

    @MainThread
    fun stopImages() { imageObservation?.cancel(); imageObservation = null }

    private data class ImageContext(val version: Long, val uid: String, val businessId: String)
    private fun isCurrentImageContext(expected: ImageContext): Boolean =
        expected.version == contextVersion && _uiState.value.cart?.ownerUid == expected.uid &&
            _uiState.value.cart?.businessId == expected.businessId

    /** Una colección por ViewModel; se cancela al liberar su ViewModelStore. */
    private fun observeCart() {
        observation?.cancel()
        receive(CartState.Loading)
        observation = viewModelScope.launch {
            try {
                repository.observeCart().collect(::receive)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                receive(CartState.ReadError)
            }
        }
    }

    private fun receive(source: CartState) {
        val current = _uiState.value
        val newUid = (source as? CartState.Ready)?.cart?.ownerUid
        // Loading también separa sesiones nuevas con el mismo UID (A → logout → A).
        if (source !is CartState.Ready || current.cart?.ownerUid != newUid) {
            contextVersion++
            operationJob?.cancel()
            operationJob = null
            confirmationFeedbackKey = null
            _uiState.value = CartUiState(source = source)
        } else {
            val pending = current.confirmation
            val stale = pending != null && pending.currentCart != source.cart
            val pendingFeedbackKey = confirmationFeedbackKey
            if (stale) confirmationFeedbackKey = null
            _uiState.value = current.copy(
                source = source,
                undoRemoval = current.undoRemoval?.takeIf { it.remainingCart == source.cart },
                productImages = if (current.cart?.businessId == source.cart.businessId) current.productImages else emptyMap(),
                confirmation = pending.takeUnless { stale },
                message = if (stale && !current.isBusy) message(
                    "El carrito cambió. Vuelve a agregar el producto para confirmar el cambio de local.",
                    feedbackKey = pendingFeedbackKey,
                ) else current.message,
            )
        }
    }

    @MainThread
    fun retryLoading() {
        if (_uiState.value.source == CartState.ReadError) observeCart()
    }

    @MainThread
    fun addProduct(storeId: String, productId: String, quantity: Int = 1, feedbackKey: String? = null) {
        if (_uiState.value.confirmation != null) return
        perform(CartUiOperation.Add(productId), feedbackKey = feedbackKey) { repository.addProduct(storeId, productId, quantity) }
    }

    /** Recibe una cantidad objetivo; Domain decide si es válida y si requiere lectura remota. */
    @MainThread
    fun changeQuantity(productId: String, quantity: Int) {
        if (_uiState.value.confirmation != null) return
        perform(CartUiOperation.ChangeQuantity(productId)) { repository.changeQuantity(productId, quantity) }
    }

    @MainThread
    fun removeProduct(productId: String) {
        if (_uiState.value.confirmation != null) return
        val removed = _uiState.value.cart?.items?.firstOrNull { it.productId == productId } ?: return
        perform(CartUiOperation.Remove(productId), removed) { repository.removeProduct(productId) }
    }

    @MainThread
    fun undoRemoval(id: Long) {
        val current = _uiState.value
        val undo = current.undoRemoval?.takeIf { it.id == id } ?: return
        if (current.isBusy || current.confirmation != null) return
        if (current.cart != undo.remainingCart) {
            dismissUndoRemoval(id)
            return
        }
        perform(CartUiOperation.Restore(undo.item.productId)) {
            val result = repository.addProduct(undo.item.storeId, undo.item.productId, undo.item.quantity)
            // Undo must never propose replacing a cart that changed during remote validation.
            if (result is CartOperationResult.ConfirmationRequired) {
                repository.cancelStoreChange(result.token)
                CartOperationResult.ConfirmationStale
            } else result
        }
    }

    @MainThread
    fun dismissUndoRemoval(id: Long) {
        if (_uiState.value.undoRemoval?.id == id) _uiState.value = _uiState.value.copy(undoRemoval = null)
    }

    @MainThread
    fun confirmStoreChange(token: String) {
        if (_uiState.value.confirmation?.token != token) return
        perform(CartUiOperation.Confirm, feedbackKey = confirmationFeedbackKey) { repository.confirmStoreChange(token) }
    }

    @MainThread
    fun cancelStoreChange(token: String) {
        if (_uiState.value.confirmation?.token != token) return
        perform(CartUiOperation.CancelConfirmation) {
            repository.cancelStoreChange(token)
            // Un token ya invalidado tampoco debe mantener abierto el diálogo.
            null
        }
    }

    @MainThread
    fun dismissMessage(id: Long) {
        if (_uiState.value.message?.id == id) _uiState.value = _uiState.value.copy(message = null)
    }

    private fun perform(operation: CartUiOperation, removed: CartProductSnapshot? = null,
        feedbackKey: String? = null, block: suspend () -> CartOperationResult?) {
        val current = _uiState.value
        if (current.isBusy || current.source !is CartState.Ready) return
        val version = contextVersion
        val uid = current.cart?.ownerUid
        val beforeCart = current.cart
        // Se reserva antes del launch: dos pulsaciones en el mismo turno no duplican la llamada.
        _uiState.value = current.copy(operation = operation, message = null, undoRemoval = null)
        operationJob = viewModelScope.launch {
            try {
                val result = block()
                if (version == contextVersion && _uiState.value.cart?.ownerUid == uid) {
                    if (result == null) {
                        confirmationFeedbackKey = null
                        _uiState.value = _uiState.value.copy(confirmation = null)
                    } else receiveResult(result, removed, beforeCart, feedbackKey)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (version == contextVersion) {
                    _uiState.value = _uiState.value.copy(message = message(
                        "No se pudo completar la operación. Revisa el carrito antes de intentarlo otra vez.",
                        feedbackKey = feedbackKey,
                    ))
                }
            } finally {
                if (version == contextVersion) {
                    _uiState.value = _uiState.value.copy(operation = null)
                    operationJob = null
                }
            }
        }
    }

    private fun receiveResult(result: CartOperationResult, removed: CartProductSnapshot?, beforeCart: Cart?, feedbackKey: String?) {
        when (result) {
            is CartOperationResult.Updated -> {
                confirmationFeedbackKey = null
                // No sustituir el flujo por una respuesta que podría ser anterior a otra escritura.
                val added = _uiState.value.operation == CartUiOperation.Confirm ||
                    _uiState.value.operation is CartUiOperation.Add
                val restored = _uiState.value.operation is CartUiOperation.Restore
                _uiState.value = _uiState.value.copy(
                    confirmation = null,
                    undoRemoval = removed?.takeIf { item -> beforeCart != null &&
                        result.cart == beforeCart.withItems(beforeCart.items.filterNot { it.productId == item.productId }) &&
                        (_uiState.value.cart == beforeCart || _uiState.value.cart == result.cart) }
                        ?.let { CartRemovalUndo(++nextMessageId, it, result.cart) },
                    message = when {
                        restored -> message("Producto recuperado en el carrito.", CartUiMessageKind.Success, feedbackKey = feedbackKey)
                        added -> message("Producto agregado al carrito.", CartUiMessageKind.Success,
                            feedbackKey = feedbackKey, showFeedback = false)
                        else -> null
                    },
                )
            }
            is CartOperationResult.ConfirmationRequired -> {
                confirmationFeedbackKey = feedbackKey.takeIf { result.currentCart == _uiState.value.cart }
                _uiState.value = if (result.currentCart == _uiState.value.cart) {
                    _uiState.value.copy(confirmation = result, message = null)
                } else {
                    _uiState.value.copy(confirmation = null, message = message(
                        "El carrito cambió. Vuelve a agregar el producto para confirmar el cambio de local.",
                        feedbackKey = feedbackKey,
                    ))
                }
            }
            CartOperationResult.SessionChanged -> observeCart()
            CartOperationResult.SignedOut -> receive(CartState.SignedOut)
            else -> {
                val invalidatesConfirmation = result == CartOperationResult.ConfirmationStale ||
                    result == CartOperationResult.AddressChanged
                if (invalidatesConfirmation) confirmationFeedbackKey = null
                _uiState.value = _uiState.value.copy(
                    confirmation = _uiState.value.confirmation.takeUnless { invalidatesConfirmation },
                    message = message(if (_uiState.value.operation is CartUiOperation.Restore && result == CartOperationResult.ConfirmationStale)
                        "El carrito cambió. No pudimos recuperar el producto." else result.message(), action =
                        if (result == CartOperationResult.AddressRequired) CartUiMessageAction.SelectAddress else null,
                        feedbackKey = feedbackKey),
                )
            }
        }
    }

    private fun message(
        text: String,
        kind: CartUiMessageKind = CartUiMessageKind.Error,
        action: CartUiMessageAction? = null,
        feedbackKey: String? = null,
        showFeedback: Boolean = true,
    ) = CartUiMessage(++nextMessageId, text, kind, action, feedbackKey, showFeedback)
}

private fun CartOperationResult.message(): String = when (this) {
    is CartOperationResult.RuleRejected -> when (reason) {
        CartChangeRejectionReason.INVALID_QUANTITY -> "La cantidad debe ser mayor que cero."
        CartChangeRejectionReason.QUANTITY_OVERFLOW -> "La cantidad solicitada es demasiado grande."
        CartChangeRejectionReason.AMOUNT_OVERFLOW -> "El importe supera el límite admitido."
        CartChangeRejectionReason.PRODUCT_NOT_IN_CART -> "El producto ya no está en tu carrito."
        CartChangeRejectionReason.INCONSISTENT_BUSINESS -> "El producto no corresponde al negocio del carrito."
    }
    is CartOperationResult.OfferRejected -> when (reason) {
        AddToCartRejectionReason.INVALID_QUANTITY -> "La cantidad debe ser mayor que cero."
        AddToCartRejectionReason.PRODUCT_INACTIVE -> "El producto ya no está disponible."
        AddToCartRejectionReason.OUT_OF_STOCK -> "El producto está agotado en este local."
        AddToCartRejectionReason.CONFIGURATION_MISSING -> "El producto no tiene una oferta disponible en este local."
        AddToCartRejectionReason.CONFIGURATION_INVALID -> "No se pudo validar el precio o la disponibilidad del producto."
        AddToCartRejectionReason.DIFFERENT_BUSINESS,
        AddToCartRejectionReason.DIFFERENT_STORE,
        AddToCartRejectionReason.DIFFERENT_PRODUCT -> "La oferta ya no corresponde al producto y local seleccionados."
    }
    CartOperationResult.OfferUnavailable -> "La oferta no está disponible para tu dirección en este momento."
    CartOperationResult.OfferNotFound -> "El producto ya no existe."
    CartOperationResult.OfferNetworkError -> "No se pudo verificar la oferta. Revisa tu conexión e inténtalo otra vez."
    CartOperationResult.OfferPermissionDenied -> "No tienes permiso para consultar esta oferta."
    CartOperationResult.OfferUnverified -> "No se pudo confirmar la oferta con el servidor. Inténtalo otra vez con conexión."
    CartOperationResult.OfferInvalidData -> "La oferta contiene datos incompletos o inválidos."
    CartOperationResult.AddressRequired -> "Selecciona una dirección de entrega para validar la oferta."
    CartOperationResult.AddressUnavailable -> "No se pudo consultar tu dirección de entrega."
    CartOperationResult.AddressChanged -> "Tu dirección cambió. Vuelve a agregar el producto para validar su cobertura."
    CartOperationResult.RemoteValidationRequired -> "Necesitas validar la oferta con conexión antes de aumentar la cantidad."
    CartOperationResult.ConfirmationStale -> "La confirmación ya no es válida. Vuelve a agregar el producto."
    CartOperationResult.StorageError -> "No se pudo actualizar el carrito. Revisa su contenido antes de intentarlo otra vez."
    is CartOperationResult.Updated,
    is CartOperationResult.ConfirmationRequired,
    CartOperationResult.SessionChanged,
    CartOperationResult.SignedOut -> error("Este resultado se representa mediante su estado, no como error.")
}
