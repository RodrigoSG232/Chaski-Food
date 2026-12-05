package com.chaskifood.app.feature.business.data

import com.chaskifood.app.core.firebase.FirebaseErrorMessages
import com.chaskifood.app.feature.business.data.remote.CommercialMutation
import com.chaskifood.app.feature.business.data.remote.NewStoreDto
import com.chaskifood.app.feature.business.data.remote.OperatingHoursDto
import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.core.firebase.FirebaseAccessControl
import com.chaskifood.app.feature.business.domain.validOperatingHours
import kotlinx.coroutines.CancellationException
import com.chaskifood.app.feature.business.domain.BusinessStore
import com.chaskifood.app.feature.business.domain.DayOfWeekEnum
import com.chaskifood.app.feature.business.domain.DayOperatingHours
import com.chaskifood.app.feature.business.domain.OperationalStatus
import com.chaskifood.app.feature.business.domain.StoreManager
import com.chaskifood.app.feature.business.domain.StoreContinuityRequired
import com.chaskifood.app.feature.business.domain.RevocationResultUncertain
import com.chaskifood.app.feature.business.domain.StoreRepository
import com.chaskifood.app.feature.business.domain.StoreStatus
import com.chaskifood.app.feature.business.domain.StoreStatusNotApplied
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageMetadata
import android.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FirebaseStoreRepository @Inject constructor(
    private val firestore: FirebaseFirestore,
    private val storage: FirebaseStorage,
    private val access: FirebaseAccessControl,
    private val commercial: CommercialOperations,
    private val lifecycle: StoreLifecycleOperations,
) : StoreRepository {

    private val storesRef by lazy { firestore.collection("stores") }
    private val managersRef by lazy { firestore.collection("store_managers") }

    override fun getStoresByBusiness(businessId: String): Flow<ApiResult<List<BusinessStore>>> = callbackFlow {
        if (businessId.isBlank()) {
            trySend(ApiResult.Success(emptyList()))
            awaitClose { }
            return@callbackFlow
        }

        val listener = storesRef.whereEqualTo("businessId", businessId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(ApiResult.Failure(FirebaseErrorMessages.userMessage(error, "Error al consultar locales."), error))
                    return@addSnapshotListener
                }

                val list = snapshot?.documents?.mapNotNull { doc ->
                    doc.toBusinessStore()
                } ?: emptyList()

                trySend(ApiResult.Success(list))
            }

        awaitClose { listener.remove() }
    }

    /** F8: el id y la imagen se preparan en el cliente; el documento lo crea foodApi en transacción con el negocio. */
    override suspend fun createStore(store: BusinessStore): ApiResult<BusinessStore> {
        return try {
            access.requireBusinessOwner(store.businessId)
            val storeId = store.id.ifBlank { storesRef.document().id } // id local, sin escritura
            val imageUrl = uploadStoreImage(store.imageUrl, store.businessId, storeId)
            val newStore = store.copy(id = storeId, imageUrl = imageUrl)
            lifecycle.create(newStore.businessId, storeId, newStore.toNewStoreDto())
            ApiResult.Success(newStore)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: StoreLifecycleFailure) {
            ApiResult.Failure(e.message.orEmpty(), e)
        } catch (e: Exception) {
            ApiResult.Failure(FirebaseErrorMessages.userMessage(e, "Error al registrar el local."), e)
        }
    }

    /** Datos descriptivos directos (reglas); el cambio ACTIVE/INACTIVE va por foodApi (F8). */
    override suspend fun updateStore(store: BusinessStore): ApiResult<BusinessStore> {
        return try {
            if (store.id.isBlank()) {
                return ApiResult.Failure("El ID del local no puede estar vacío.")
            }

            access.requireBusinessOwner(store.businessId)
            val existing = storesRef.document(store.id).get().await()
            check(existing.getString("businessId") == store.businessId) { "Local no autorizado." }
            val oldImageUrl = existing.getString("imageUrl").orEmpty()
            val imageUrl = uploadStoreImage(store.imageUrl, store.businessId, store.id)
            val data = mapOf(
                "name" to store.name,
                "imageUrl" to imageUrl,
                "address" to store.address,
                "latitude" to store.latitude,
                "longitude" to store.longitude,
                "phone" to store.phone,
            )

            storesRef.document(store.id).update(data).await()
            if (imageUrl != oldImageUrl && oldImageUrl.startsWith("https://")) {
                runCatching { storage.getReferenceFromUrl(oldImageUrl).delete().await() }
            }
            val previous = existing.getString("status")
            if (previous != "SUSPENDED" && previous != store.status.name && store.status != StoreStatus.SUSPENDED) {
                // Los datos ya están guardados: un fallo aquí es un resultado parcial, no un error general.
                val status = setStoreStatus(store.id, store.status)
                if (status is ApiResult.Failure) return status
            }
            ApiResult.Success(store.copy(imageUrl = imageUrl))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: StoreLifecycleFailure) {
            ApiResult.Failure(e.message.orEmpty(), e)
        } catch (e: Exception) {
            ApiResult.Failure(FirebaseErrorMessages.userMessage(e, "Error al actualizar la información del local."), e)
        }
    }

    override suspend fun setStoreStatus(storeId: String, status: StoreStatus): ApiResult<Unit> =
        storeStatusOutcome(storeId, status) { lifecycle.setStatus(storeId, status.name) }

    override fun getManagersByBusiness(businessId: String): Flow<ApiResult<List<StoreManager>>> = callbackFlow {
        if (businessId.isBlank()) {
            trySend(ApiResult.Success(emptyList()))
            awaitClose { }
            return@callbackFlow
        }

        val listener = managersRef.whereEqualTo("businessId", businessId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(ApiResult.Failure(FirebaseErrorMessages.userMessage(error, "Error al consultar responsables."), error))
                    return@addSnapshotListener
                }

                val list = snapshot?.documents?.mapNotNull { doc ->
                    if (!doc.exists() || doc.getString("bindingState") == "REVOKED") return@mapNotNull null
                    val data = doc.data ?: return@mapNotNull null
                    @Suppress("UNCHECKED_CAST")
                    val assignedIds = (data["assignedStoreIds"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList()

                    StoreManager(
                        id = doc.id,
                        businessId = data["businessId"] as? String ?: "",
                        email = data["email"] as? String ?: "",
                        fullName = data["fullName"] as? String ?: "",
                        phone = data["phone"] as? String ?: "",
                        assignedStoreIds = assignedIds,
                        createdAt = (data["createdAt"] as? Number)?.toLong() ?: System.currentTimeMillis(),
                        verified = doc.getString("bindingState") == "VERIFIED" && !doc.getString("boundUid").isNullOrBlank(),
                    )
                } ?: emptyList()

                trySend(ApiResult.Success(list))
            }

        awaitClose { listener.remove() }
    }

    override suspend fun assignManager(manager: StoreManager): ApiResult<StoreManager> {
        return try {
            val actor = access.requireUser()
            access.requireBusinessOwner(manager.businessId)
            require(manager.assignedStoreIds.isNotEmpty()) { "Selecciona al menos un local." }
            for (id in manager.assignedStoreIds) {
                check(storesRef.document(id).get().await().getString("businessId") == manager.businessId) { "Local ajeno al negocio." }
            }
            val email = manager.email.trim().lowercase(java.util.Locale.ROOT)
            require(email.contains('@') && !email.contains('/')) { "Correo de responsable inválido." }
            val managerId = manager.businessId + "_" + email
            val previousEmail = if (manager.id.isNotBlank() && manager.id != managerId) {
                check(manager.id.startsWith(manager.businessId + "_")) { "Responsable ajeno al negocio." }
                manager.id.removePrefix(manager.businessId + "_")
            } else null
            commercial.execute(CommercialMutation("ASSIGN", businessId = manager.businessId, email = email,
                storeIds = manager.assignedStoreIds.distinct().sorted(), fullName = manager.fullName, phone = manager.phone,
                previousEmail = previousEmail), actor.uid, actor)
            val updatedManager = manager.copy(id = managerId, email = email)
            ApiResult.Success(updatedManager)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ApiResult.Failure(FirebaseErrorMessages.userMessage(e, "Error al asignar el responsable."), e)
        }
    }

    override suspend fun revokeManagerUrgently(businessId: String, email: String, reason: String): ApiResult<Int> = try {
        val trimmed = reason.trim()
        require(trimmed.length in 10..300) { "Indica un motivo de entre 10 y 300 caracteres." }
        val actor = access.requireUser()
        access.requireBusinessOwner(businessId)
        val result = commercial.execute(CommercialMutation("REVOKE", businessId = businessId,
            email = email.trim().lowercase(java.util.Locale.ROOT), urgent = true, reason = trimmed), actor.uid, actor)
        if (result.urgent != true || (result.ordersNeedingAttention ?: -1) !in 0..100) throw CommercialFailure("INVALID_RESPONSE", true)
        ApiResult.Success(result.ordersNeedingAttention!!)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (e: Exception) { revocationFailure(e, "No se pudo revocar el acceso.") }

    override suspend fun revokeManager(businessId: String, email: String): ApiResult<Unit> = try {
        val actor = access.requireUser()
        access.requireBusinessOwner(businessId)
        commercial.execute(CommercialMutation("REVOKE", businessId = businessId,
            email = email.trim().lowercase(java.util.Locale.ROOT)), actor.uid, actor)
        ApiResult.Success(Unit)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) { revocationFailure(error, "No se pudo retirar la asignación.") }

    /** Maps the transport-level failure to domain errors the presentation layer can act on. */
    private fun revocationFailure(error: Exception, fallback: String): ApiResult.Failure {
        val message = userFacingMessage(error, fallback)
        val domain = when {
            error is CommercialFailure && error.code == "STORE_ORDERS_NEED_MANAGER" -> StoreContinuityRequired(message)
            error is CommercialFailure && error.uncertain -> RevocationResultUncertain(message)
            else -> error
        }
        return ApiResult.Failure(message, domain)
    }

    /**
     * Las excepciones de dominio ([CommercialFailure] y los `check`/`require` con mensaje propio, p. ej. de [FirebaseAccessControl]) ya traen un mensaje
     * en español pensado para la persona; los errores del SDK de Firebase se traducen con [FirebaseErrorMessages].
     */
    private fun userFacingMessage(error: Exception, fallback: String): String = when (error) {
        is CommercialFailure, is StoreLifecycleFailure, is IllegalStateException, is IllegalArgumentException ->
            error.message?.takeUnless { it.isBlank() || it == "Failed requirement." || it == "Check failed." } ?: fallback
        else -> FirebaseErrorMessages.userMessage(error, fallback)
    }

    override fun getStoresForManager(managerEmailOrUid: String): Flow<ApiResult<List<BusinessStore>>> = callbackFlow {
        if (managerEmailOrUid.isBlank()) {
            trySend(ApiResult.Success(emptyList()))
            awaitClose { }
            return@callbackFlow
        }

        val user = try {
            access.requireUser().also { user ->
                if (!user.isEmailVerified) {
                    user.reload().await()
                    if (user.isEmailVerified) user.getIdToken(true).await()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            trySend(ApiResult.Failure("No se pudo comprobar tu cuenta. Vuelve a intentarlo.", error))
            close()
            return@callbackFlow
        }
        val email = user.email?.lowercase()
        if (email.isNullOrBlank() || !user.isEmailVerified || !email.equals(managerEmailOrUid, ignoreCase = true)) {
            trySend(ApiResult.Failure("Verifica tu correo para consultar los locales asignados."))
            close()
            return@callbackFlow
        }
        run {
            try { commercial.ensureBinding(user.uid) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { trySend(ApiResult.Failure(userFacingMessage(error, "No se pudo comprobar la vinculación."), error)); close(); return@callbackFlow }
        }
        val storeListeners = mutableListOf<ListenerRegistration>()
        var generation = 0
        val query = managersRef.whereEqualTo("email", email)
            .whereEqualTo("boundUid", user.uid).whereEqualTo("bindingState", "VERIFIED")
        val managerListener = query.addSnapshotListener { snapshot, error ->
            if (error != null) { trySend(ApiResult.Failure("No se pudieron consultar tus asignaciones.", error)); return@addSnapshotListener }
            storeListeners.forEach { it.remove() }; storeListeners.clear()
            val currentGeneration = ++generation
            // Las reglas autorizan el list por negocio: cada consulta se restringe por businessId
            // además de por id para que Firestore pueda evaluar managerOf(id, businessId).
            val chunks = managerStoreQueryChunks(snapshot?.documents.orEmpty().map { doc ->
                doc.getString("businessId").orEmpty() to
                    (doc.get("assignedStoreIds") as? List<*>)?.filterIsInstance<String>().orEmpty()
            })
            if (chunks.isEmpty()) { trySend(ApiResult.Success(emptyList())); return@addSnapshotListener }
            val results = mutableMapOf<Int, List<BusinessStore>>()
            chunks.forEachIndexed { index, (businessId, chunk) ->
                storeListeners += storesRef.whereEqualTo("businessId", businessId)
                    .whereIn(FieldPath.documentId(), chunk).addSnapshotListener { stores, failure ->
                    if (currentGeneration != generation) return@addSnapshotListener
                    // N2: con el negocio suspendido las reglas niegan el catálogo operativo al responsable;
                    // esos locales se omiten en vez de invalidar los de otros negocios asignados.
                    if (failure != null && failure.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                        trySend(ApiResult.Failure("No se pudieron cargar tus locales.", failure))
                    } else {
                        results[index] = if (failure != null) emptyList()
                        else stores?.documents?.mapNotNull { it.toBusinessStore() }.orEmpty()
                        if (results.size == chunks.size) trySend(ApiResult.Success(results.toSortedMap().values.flatten()))
                    }
                }
            }
        }
        awaitClose { managerListener.remove(); storeListeners.forEach { it.remove() } }
    }

    override suspend fun updateOperationalStatus(
        storeId: String,
        status: OperationalStatus,
        pauseReason: String?,
    ): ApiResult<Unit> {
        return try {
            access.requireStoreOperator(storeId)
            val data = mutableMapOf<String, Any>(
                "operationalStatus" to status.name,
                "pauseReason" to (pauseReason ?: ""),
            )
            storesRef.document(storeId).update(data).await()
            ApiResult.Success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ApiResult.Failure(FirebaseErrorMessages.userMessage(e, "Error al actualizar el estado operativo del local."), e)
        }
    }

    override suspend fun updateOperatingHours(
        storeId: String,
        hours: List<DayOperatingHours>,
    ): ApiResult<Unit> {
        return try {
            require(validOperatingHours(hours)) { "Usa siete días distintos y horas HH:mm válidas; apertura y cierre deben diferir." }
            access.requireStoreOperator(storeId)
            val hoursData = hours.map { h ->
                mapOf(
                    "dayOfWeek" to h.dayOfWeek.name,
                    "openTime" to h.openTime,
                    "closeTime" to h.closeTime,
                    "enabled" to h.enabled,
                )
            }
            storesRef.document(storeId).update("operatingHours", hoursData).await()
            ApiResult.Success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ApiResult.Failure(FirebaseErrorMessages.userMessage(e, "Error al actualizar los horarios del local."), e)
        }
    }

    private fun DocumentSnapshot.toBusinessStore(): BusinessStore? {
        if (!exists()) return null
        val data = data ?: return null
        val statusStr = data["status"] as? String ?: "INACTIVE"
        val opStatusStr = data["operationalStatus"] as? String ?: "CLOSED"
        val rawHours = data["operatingHours"] as? List<*>

        val parsedHours = rawHours?.mapNotNull { h ->
            val map = h as? Map<*, *> ?: return@mapNotNull null
            val dayName = map["dayOfWeek"] as? String ?: return@mapNotNull null
            val dayEnum = DayOfWeekEnum.entries.find { it.name == dayName } ?: return@mapNotNull null
            DayOperatingHours(
                dayOfWeek = dayEnum,
                openTime = map["openTime"] as? String ?: "08:00",
                closeTime = map["closeTime"] as? String ?: "22:00",
                enabled = map["enabled"] as? Boolean ?: true,
            )
        } ?: emptyList()

        return BusinessStore(
            id = id,
            businessId = data["businessId"] as? String ?: "",
            name = data["name"] as? String ?: "",
            imageUrl = (data["imageUrl"] as? String)?.takeIf { it.isNotBlank() },
            address = data["address"] as? String ?: "",
            latitude = (data["latitude"] as? Number)?.toDouble() ?: 0.0,
            longitude = (data["longitude"] as? Number)?.toDouble() ?: 0.0,
            deliveryRadiusKm = (data["deliveryRadiusKm"] as? Number)?.toDouble()
                ?: com.chaskifood.app.feature.business.domain.DEFAULT_DELIVERY_RADIUS_KM,
            phone = data["phone"] as? String ?: "",
            status = StoreStatus.entries.find { it.name == statusStr } ?: StoreStatus.INACTIVE,
            operationalStatus = OperationalStatus.entries.find { it.name == opStatusStr } ?: OperationalStatus.CLOSED,
            pauseReason = data["pauseReason"] as? String,
            operatingHours = parsedHours,
            createdAt = (data["createdAt"] as? Number)?.toLong() ?: System.currentTimeMillis(),
            suspensionReason = data["suspensionReason"] as? String,
        )
    }

    private suspend fun uploadStoreImage(source: String?, businessId: String, storeId: String): String {
        val value = source.orEmpty()
        if (!value.startsWith("data:image/jpeg;base64,")) {
            require(value.isBlank() || value.startsWith("https://")) { "Formato de imagen no válido." }
            return value
        }
        val bytes = withContext(Dispatchers.Default) {
            Base64.decode(value.substringAfter(","), Base64.NO_WRAP)
        }
        require(bytes.isNotEmpty() && bytes.size <= 5 * 1024 * 1024) {
            "La imagen debe pesar menos de 5 MB."
        }
        val reference = storage.reference.child(
            "businesses/$businessId/stores/$storeId/${UUID.randomUUID()}.jpg",
        )
        reference.putBytes(
            bytes,
            StorageMetadata.Builder().setContentType("image/jpeg").build(),
        ).await()
        return reference.downloadUrl.await().toString()
    }

    /** F8: SUSPENDED/ACTIVE administrativo con auditoría, ejecutado por foodApi (reactivar exige negocio APPROVED). */
    override suspend fun setAdministrativeStatus(storeId: String, status: StoreStatus, reason: String?): ApiResult<Unit> {
        return try {
            access.requireAdmin()
            require(status == StoreStatus.SUSPENDED || status == StoreStatus.ACTIVE)
            require(status != StoreStatus.SUSPENDED || !reason.isNullOrBlank()) { "Indica el motivo de suspensión." }
            lifecycle.setAdminStatus(storeId, status.name, reason?.trim()?.takeIf { it.isNotEmpty() })
            ApiResult.Success(Unit)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { ApiResult.Failure(userFacingMessage(error, "No se pudo actualizar el local."), error) }
    }

}

/**
 * Traduce el cambio de estado por foodApi a [ApiResult]: cualquier fallo lleva causa [StoreStatusNotApplied] para que la
 * presentación distinga «datos guardados, estado no». SUSPENDED nunca se pide desde aquí (es administrativo).
 */
internal suspend fun storeStatusOutcome(
    storeId: String,
    status: StoreStatus,
    request: suspend () -> Unit,
): ApiResult<Unit> {
    if (status == StoreStatus.SUSPENDED || storeId.isBlank()) {
        val reason = "Solo un administrador puede suspender o reactivar un local suspendido."
        return ApiResult.Failure(reason, StoreStatusNotApplied(storeId, status, reason, uncertain = false))
    }
    return try {
        request()
        ApiResult.Success(Unit)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: StoreLifecycleFailure) {
        val reason = failure.message.orEmpty()
        ApiResult.Failure(reason, StoreStatusNotApplied(storeId, status, reason, failure.uncertain))
    } catch (other: Exception) {
        val reason = storeLifecycleMessage("RESULT_UNCERTAIN", true)
        ApiResult.Failure(reason, StoreStatusNotApplied(storeId, status, reason, uncertain = true))
    }
}

internal fun BusinessStore.toNewStoreDto() = NewStoreDto(
    name = name, imageUrl = imageUrl.orEmpty(), address = address, latitude = latitude, longitude = longitude,
    deliveryRadiusKm = deliveryRadiusKm, phone = phone, status = status.name,
    operatingHours = operatingHours.map { OperatingHoursDto(it.dayOfWeek.name, it.openTime, it.closeTime, it.enabled) },
)

/**
 * Agrupa los locales asignados por negocio y los divide en bloques de 10 ids, de modo que cada
 * consulta de `stores` quede restringida por `businessId` (requisito de las reglas de lectura).
 */
internal fun managerStoreQueryChunks(
    assignments: List<Pair<String, List<String>>>,
): List<Pair<String, List<String>>> = assignments
    .filter { (businessId, _) -> businessId.isNotBlank() }
    .groupBy({ it.first }, { it.second })
    .toSortedMap()
    .flatMap { (businessId, storeLists) ->
        storeLists.flatten().filter { it.isNotBlank() }.distinct().chunked(10).map { businessId to it }
    }
