package com.chaskifood.app.feature.auth.domain

data class AuthUser(
    val uid: String,
    val email: String?,
    val displayName: String?,
    val phoneNumber: String? = null,
    val isAdmin: Boolean = false,
    /** HU34: shown in Account; permissions never rely on it (the backend checks the verified token). */
    val emailVerified: Boolean = false,
)
