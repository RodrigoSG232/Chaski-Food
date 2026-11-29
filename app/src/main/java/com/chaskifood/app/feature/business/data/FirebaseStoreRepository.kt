package com.chaskifood.app.feature.business.data

import com.chaskifood.app.core.firebase.FirebaseErrorMessages
import com.chaskifood.app.feature.business.data.remote.CommercialMutation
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

    override suspend fun createStore(store: BusinessStore): ApiResult<BusinessStore> {
        return try {
            access.requireBusinessOwner(store.businessId)
            val docRef = storesRef.document()
            val storeId = docRef.id
            val imageUrl = uploadStoreImage(store.imageUrl, store.businessId, storeId)
            val newStore = store.copy(id = storeId, imageUrl = imageUrl)

            val hoursData = newStore.operatingHours.map { h ->
                mapOf(
                    "dayOfWeek" to h.dayOfWeek.name,
                    "openTime" to h.openTime,
                    "closeTime" to h.closeTime,
                    "enabled" to h.enabled,
                )
            }

            val data = mapOf(
                "businessId" to newStore.businessId,
                "name" to newStore.name,
                "imageUrl" to (newStore.imageUrl ?: ""),
                "address" to newStore.address,
                "latitude" to newStore.latitude,
                "longitude" to newStore.longitude,
                "deliveryRadiusKm" to newStore.deliveryRadiusKm,
                "phone" to newStore.phone,
                "status" to newStore.status.name,
                "operationalStatus" to newStore.operationalStatus.name,
                "pauseReason" to (newStore.pauseReason ?: ""),
                "operatingHours" to hoursData,
                "createdAt" to newStore.createdAt,
            )

            docRef.set(data).await()
            ApiResult.Success(newStore)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ApiResult.Failure(FirebaseErrorMessages.userMessage(e, "Error al registrar el local."), e)
        }
    }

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
                "status" to if (existing.getString("status") == "SUSPENDED") "SUSPENDED" else store.status.name,
            )

            storesRef.document(store.id).update(data).await()
            if (imageUrl != oldImageUrl && oldImageUrl.startsWith("https://")) {
                runCatching { storage.getReferenceFromUrl(oldImageUrl).delete().await() }
            }
            ApiResult.Success(store.copy(imageUrl = imageUrl))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ApiResult.Failure(FirebaseErrorMessages.userMessage(e, "Error al actualizar la información del local."), e)
        }
    }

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
        val message = error.message ?: fallback
        val domain = when {
            error is CommercialFailure && error.code == "STORE_ORDERS_NEED_MANAGER" -> StoreContinuityRequired(message)
            error is CommercialFailure && error.uncertain -> RevocationResultUncertain(message)
            else -> error
        }
        return ApiResult.Failure(message, domain)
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
            catch (error: Exception) { trySend(ApiResult.Failure(error.message ?: "No se pudo comprobar la vinculación.", error)); close(); return@callbackFlow }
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

    override suspend fun setAdministrativeStatus(storeId: String, status: StoreStatus, reason: String?): ApiResult<Unit> {
        return try {
            val admin = access.requireAdmin()
            require(status == StoreStatus.SUSPENDED || status == StoreStatus.ACTIVE)
            require(status != StoreStatus.SUSPENDED || !reason.isNullOrBlank()) { "Indica el motivo de suspensión." }
            val reference = storesRef.document(storeId)
            val audit = firestore.collection("audit_logs").document()
            firestore.runTransaction { transaction ->
                val existing = transaction.get(reference)
                check(existing.exists()) { "El local ya no existe." }
                val previous = existing.getString("status")
                check(if (status == StoreStatus.ACTIVE) previous == "SUSPENDED" else previous in listOf("ACTIVE", "INACTIVE")) {
                    "El estado del local cambió. Actualiza la lista."
                }
                check(access.requireUser().uid == admin.uid) { "La sesión cambió." }
                transaction.update(reference, mapOf(
                    "status" to status.name, "suspensionReason" to if (status == StoreStatus.SUSPENDED) reason?.trim() else null,
                    "lastAuditId" to audit.id, "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                ))
                transaction.set(audit, mapOf(
                    "adminUid" to admin.uid, "adminEmail" to (admin.email ?: admin.uid),
                    "action" to if (status == StoreStatus.SUSPENDED) "SUSPENDER_LOCAL" else "REACTIVAR_LOCAL",
                    "targetStoreId" to storeId, "targetBusinessId" to existing.getString("businessId"),
                    "targetBusinessName" to existing.getString("name"), "targetRuc" to "", "details" to reason?.trim(),
                    "previousStatus" to previous, "newStatus" to status.name,
                    "timestamp" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                ))
            }.await()
            ApiResult.Success(Unit)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { ApiResult.Failure(error.message ?: "No se pudo actualizar el local.", error) }
    }
}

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
