package com.chaskifood.app.core.firebase

import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.firestore.FirebaseFirestoreException

/**
 * Traduce errores de Firebase (Auth y Firestore) a mensajes en español para la persona. Nunca devuelve el texto
 * técnico del SDK (en inglés, a veces con rutas o identificadores). [forCode] es pura para probarla en la JVM;
 * [userMessage] solo extrae el código de la excepción. El mensaje propio de cada operación va como [fallback].
 */
object FirebaseErrorMessages {
    const val NETWORK = "No hay conexión. Revisa tu internet e inténtalo de nuevo."
    const val PERMISSION = "No tienes permiso para realizar esta acción."
    const val TOO_MANY = "Demasiados intentos. Espera un momento e inténtalo de nuevo."
    const val NOT_FOUND = "La información ya no existe. Actualiza e inténtalo de nuevo."
    const val SESSION = "Tu sesión expiró. Vuelve a iniciar sesión."

    /** Admite códigos de Firestore (PERMISSION_DENIED) y de Auth (ERROR_NETWORK_REQUEST_FAILED, auth/network-request-failed). */
    fun forCode(code: String?, fallback: String): String =
        when (code?.trim()?.uppercase()?.removePrefix("AUTH/")?.replace('-', '_')?.removePrefix("ERROR_")) {
            "UNAVAILABLE", "DEADLINE_EXCEEDED", "NETWORK_REQUEST_FAILED" -> NETWORK
            "PERMISSION_DENIED" -> PERMISSION
            "UNAUTHENTICATED", "USER_TOKEN_EXPIRED", "INVALID_USER_TOKEN", "REQUIRES_RECENT_LOGIN", "USER_DISABLED" -> SESSION
            "RESOURCE_EXHAUSTED", "TOO_MANY_REQUESTS" -> TOO_MANY
            "NOT_FOUND", "USER_NOT_FOUND" -> NOT_FOUND
            else -> fallback
        }

    fun userMessage(error: Throwable, fallback: String): String = when (error) {
        is FirebaseNetworkException -> NETWORK
        is FirebaseTooManyRequestsException -> TOO_MANY
        is FirebaseFirestoreException -> forCode(error.code.name, fallback)
        is FirebaseAuthException -> forCode(error.errorCode, fallback)
        else -> fallback
    }
}
