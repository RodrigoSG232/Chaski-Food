package com.chaskifood.app.feature.auth.data

/**
 * HU01: traduce el código de error de Firebase Authentication (FirebaseAuthException.errorCode) al mensaje
 * que ve la persona al registrarse. Es una función pura (sin SDK) para poder probarla en la JVM;
 * el repositorio solo extrae el código y delega aquí. Nunca expone el texto técnico (en inglés) del SDK.
 */
internal object SignUpErrorMessages {
    const val EMAIL_ALREADY_REGISTERED = "Este correo ya está registrado. Inicia sesión o recupera tu contraseña."
    const val INVALID_EMAIL = "El correo electrónico no es válido."
    const val WEAK_PASSWORD = "La contraseña es demasiado débil. Usa al menos 6 caracteres."
    const val GENERIC = "No se pudo crear la cuenta. Revisa tu conexión e inténtalo de nuevo."

    /** [errorCode] admite el formato del SDK Android (ERROR_EMAIL_ALREADY_IN_USE) y el de la API REST (email-already-in-use). */
    fun forCode(errorCode: String?): String = when (errorCode?.trim()?.uppercase()?.removePrefix("AUTH/")?.replace('-', '_')?.removePrefix("ERROR_")) {
        "EMAIL_ALREADY_IN_USE", "EMAIL_EXISTS" -> EMAIL_ALREADY_REGISTERED
        "INVALID_EMAIL" -> INVALID_EMAIL
        "WEAK_PASSWORD" -> WEAK_PASSWORD
        else -> GENERIC
    }
}
