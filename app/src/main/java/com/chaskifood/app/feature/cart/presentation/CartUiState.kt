package com.chaskifood.app.feature.cart.presentation

import com.chaskifood.app.feature.cart.domain.Cart
import com.chaskifood.app.feature.cart.domain.CartOperationResult
import com.chaskifood.app.feature.cart.domain.CartProductSnapshot
import com.chaskifood.app.feature.cart.domain.CartState

/** El contenido observado es la fuente de productos, cantidades e importes en céntimos. */
data class CartUiState(
    val source: CartState = CartState.Loading,
    val operation: CartUiOperation? = null,
    val confirmation: CartOperationResult.ConfirmationRequired? = null,
    val message: CartUiMessage? = null,
    /** Visual metadata only; never changes the persisted purchase snapshot or its revision. */
    val productImages: Map<String, String> = emptyMap(),
    val undoRemoval: CartRemovalUndo? = null,
) {
    val cart: Cart? get() = (source as? CartState.Ready)?.cart
    val totalUnits: Long? get() = cart?.items?.sumOf { it.quantity.toLong() }
    val isEmpty: Boolean get() = cart?.items?.isEmpty() == true
    val isBusy: Boolean get() = operation != null
    fun feedbackFor(key: String?): CartUiMessage? = message?.takeIf { key != null && it.feedbackKey == key }
}

sealed interface CartUiOperation {
    data class Add(val productId: String) : CartUiOperation
    data class ChangeQuantity(val productId: String) : CartUiOperation
    data class Remove(val productId: String) : CartUiOperation
    data class Restore(val productId: String) : CartUiOperation
    data object Confirm : CartUiOperation
    data object CancelConfirmation : CartUiOperation
}

/** One removal can be undone while the observed cart still matches its result. */
data class CartRemovalUndo(val id: Long, val item: CartProductSnapshot, val remainingCart: Cart)

/** Aviso persistente hasta descartarlo; el ID evita descartar un aviso posterior por error. */
enum class CartUiMessageKind { Error, Success }

enum class CartUiMessageAction { SelectAddress }

data class CartUiMessage(
    val id: Long,
    val text: String,
    val kind: CartUiMessageKind = CartUiMessageKind.Error,
    val action: CartUiMessageAction? = null,
    /** UI-only key of the add attempt; never sent to the repository or backend. */
    val feedbackKey: String? = null,
    /** Controls inline feedback; transient snackbars may still present this result. */
    val showFeedback: Boolean = true,
)
