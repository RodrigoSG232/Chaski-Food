package com.chaskifood.app.feature.profile.domain

/**
 * HU03: teléfono de CONTACTO del perfil (users/{uid}.phone). No es una credencial: no se verifica por SMS
 * ni cambia el número de Firebase Authentication, y no altera pedidos históricos (guardan su propia copia).
 *
 * Regla elegida: móvil peruano de 9 dígitos que empieza por 9. Se admite escribirlo con prefijo +51 / 0051 / 51
 * y con espacios, guiones, puntos o paréntesis. Se guarda normalizado en E.164 (+519XXXXXXXX) para que todos
 * los lectores (app, Functions, reglas) comparen un único formato. Vacío = quitar el teléfono.
 */
sealed interface ContactPhoneInput {
    /** [e164] es null cuando la persona dejó el campo vacío para quitarlo. */
    data class Valid(val e164: String?) : ContactPhoneInput
    data class Invalid(val message: String) : ContactPhoneInput
}

object ContactPhone {
    const val INVALID_MESSAGE = "Ingresa un celular peruano de 9 dígitos que empiece por 9 (por ejemplo, 987 654 321)."
    private val separators = Regex("[\\s().\\-]")
    private val national = Regex("^9[0-9]{8}$")
    private val stored = Regex("^\\+519[0-9]{8}$")

    fun parse(raw: String): ContactPhoneInput {
        val compact = raw.replace(separators, "")
        if (compact.isEmpty()) return ContactPhoneInput.Valid(null)
        val digits = when {
            compact.startsWith("+51") -> compact.removePrefix("+51")
            compact.startsWith("0051") -> compact.removePrefix("0051")
            compact.length == 11 && compact.startsWith("51") -> compact.removePrefix("51")
            else -> compact
        }
        return if (national.matches(digits)) ContactPhoneInput.Valid("+51$digits")
        else ContactPhoneInput.Invalid(INVALID_MESSAGE)
    }

    /** Presentación legible de un valor guardado; un valor inesperado se muestra tal cual, sin inventar dígitos. */
    fun display(storedValue: String?): String {
        if (storedValue.isNullOrBlank()) return ""
        if (!stored.matches(storedValue)) return storedValue
        val d = storedValue.removePrefix("+51")
        return "+51 ${d.substring(0, 3)} ${d.substring(3, 6)} ${d.substring(6)}"
    }
}

/** Acceso al teléfono de contacto de la cuenta con sesión iniciada. */
interface ProfileContactRepository {
    /** Teléfono guardado (E.164) o null si no hay; Failure si no se pudo leer. */
    suspend fun currentPhone(): com.chaskifood.app.core.common.ApiResult<String?>
    /** [e164] ya validado por [ContactPhone.parse]; null elimina el campo. */
    suspend fun updatePhone(e164: String?): com.chaskifood.app.core.common.ApiResult<Unit>
}
