package com.chaskifood.app.feature.profile.data

import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.feature.profile.domain.ContactPhone
import com.chaskifood.app.feature.profile.domain.ContactPhoneInput
import com.chaskifood.app.feature.profile.domain.ProfileContactRepository
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

/** HU03: lee y escribe solo users/{uid}.phone (y updatedAt). No toca Auth ni pedidos. */
@Singleton
class FirestoreProfileContactRepository @Inject constructor(
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
) : ProfileContactRepository {

    override suspend fun currentPhone(): ApiResult<String?> {
        val uid = auth.currentUser?.uid ?: return ApiResult.Failure("Vuelve a iniciar sesión.")
        return try {
            val snapshot = firestore.collection("users").document(uid).get().await()
            ApiResult.Success(snapshot.getString("phone")?.takeIf { it.isNotBlank() })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ApiResult.Failure("No se pudo cargar tu teléfono de contacto.", e)
        }
    }

    override suspend fun updatePhone(e164: String?): ApiResult<Unit> {
        // Defensa en profundidad: la capa de datos no escribe nada que el dominio no acepte.
        if (e164 != null && ContactPhone.parse(e164) != ContactPhoneInput.Valid(e164)) {
            return ApiResult.Failure(ContactPhone.INVALID_MESSAGE)
        }
        val uid = auth.currentUser?.uid ?: return ApiResult.Failure("Vuelve a iniciar sesión.")
        return try {
            firestore.collection("users").document(uid).update(mapOf(
                "phone" to (e164 ?: FieldValue.delete()),
                "updatedAt" to FieldValue.serverTimestamp(),
            )).await()
            ApiResult.Success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: FirebaseFirestoreException) {
            ApiResult.Failure(
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) "No tienes permiso para actualizar este teléfono."
                else "No se pudo guardar el teléfono. Revisa tu conexión e inténtalo de nuevo.", e,
            )
        } catch (e: Exception) {
            ApiResult.Failure("No se pudo guardar el teléfono. Revisa tu conexión e inténtalo de nuevo.", e)
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ProfileDataModule {
    @Binds
    abstract fun bindProfileContactRepository(impl: FirestoreProfileContactRepository): ProfileContactRepository
}
