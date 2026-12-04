package com.chaskifood.app.feature.business.presentation

import android.app.Activity
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.feature.auth.domain.*
import com.chaskifood.app.feature.business.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ManageStoresViewModelTest {
    @Test fun `doble toque crea un solo local y confirma una sola vez`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores().apply { saveGate = CompletableDeferred() }
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        var confirmations = 0
        try {
            runCurrent()
            repeat(2) {
                model.saveStore("", "owner", "Local", "Dirección", "-12", "-77", "9999999", StoreStatus.ACTIVE) { confirmations++ }
            }
            runCurrent()
            assertEquals(1, stores.writeCount)
            assertTrue(model.saving.value)
            assertEquals(0, confirmations)
            stores.saveGate!!.complete(Unit)
            runCurrent()
            assertFalse(model.saving.value)
            assertEquals(1, confirmations)
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }

    // HU34 (D-C10): the ordinary revocation shows the backend's own message; a blocked or uncertain result is not success.
    @Test fun `retiro ordinario confirma solo con exito y muestra el rechazo del backend`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores()
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        val manager = StoreManager("owner_maria@x.pe", "owner", "maria@x.pe", "María", verified = true)
        var closed = 0
        try {
            runCurrent()
            model.revokeManager(manager) { closed++ }; runCurrent()
            assertEquals(listOf("maria@x.pe"), stores.revoked); assertEquals(1, closed)
            assertFalse(model.actionMessage.value!!.contains("cliente")) // never claims the account becomes a client
            stores.revokeResult = ApiResult.Failure("El local tiene pedidos que necesitan atención y nadie más puede atenderlos.")
            model.revokeManager(manager) { closed++ }; runCurrent()
            assertEquals(1, closed); assertTrue(model.actionMessage.value!!.contains("pedidos que necesitan atención"))
            model.revokeManager(manager.copy(businessId = "otro")) { closed++ }; runCurrent()
            assertEquals(2, stores.revoked.size) // a manager of another business is ignored locally
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }

    // HU34 (pjNO4, D-C10): urgent revocation states driven by the repository's domain errors.
    @Test fun `revocacion urgente valida el motivo, informa pedidos y distingue bloqueo e incertidumbre`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores()
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        val manager = StoreManager("owner_maria@x.pe", "owner", "maria@x.pe", "María", verified = true)
        var closed = 0
        try {
            runCurrent()
            model.revokeManagerUrgently(manager, "   corto   ") { closed++ }; runCurrent()
            assertTrue(stores.urgentReasons.isEmpty()); assertEquals(0, closed) // invalid reason never reaches the backend
            stores.urgentResult = ApiResult.Success(100)
            model.revokeManagerUrgently(manager, "  Perdió su teléfono y no responde  ") { closed++ }; runCurrent()
            assertEquals(listOf("Perdió su teléfono y no responde"), stores.urgentReasons) // trimmed like the backend
            assertEquals(RevocationOutcome.Done("María", urgent = true, ordersNeedingAttention = 100), model.revocation.value)
            assertEquals("100 o más pedidos", ordersText(100)); assertEquals("1 pedido", ordersText(1)); assertEquals(1, closed)

            stores.revokeResult = ApiResult.Failure("bloqueado", StoreContinuityRequired("bloqueado"))
            model.revokeManager(manager) { closed++ }; runCurrent()
            assertEquals(RevocationOutcome.Blocked(manager.id), model.revocation.value); assertEquals(1, closed)

            stores.urgentResult = ApiResult.Failure("No se pudo confirmar el resultado.", RevocationResultUncertain("x"))
            model.revokeManagerUrgently(manager, "Perdió su teléfono y no responde") { closed++ }; runCurrent()
            assertEquals(RevocationOutcome.Uncertain(manager.id), model.revocation.value); assertEquals(1, closed) // not a success
            model.clearRevocation(); assertEquals(null, model.revocation.value)
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun `fallo de guardado conserva dialogo y permite reintentar`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores().apply { writeFailure = "Sin conexión" }
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        var confirmations = 0
        try {
            runCurrent()
            fun save() = model.saveStore("", "owner", "Local", "Dirección", "-12", "-77", "9999999", StoreStatus.ACTIVE) { confirmations++ }
            save(); runCurrent()
            assertEquals(0, confirmations)
            assertEquals("Sin conexión", model.actionMessage.value)
            assertFalse(model.saving.value)
            stores.writeFailure = null
            save(); runCurrent()
            assertEquals(1, confirmations)
            assertEquals(2, stores.writeCount)
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun `editar datos conserva pausa horarios y fecha original`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores()
        val original = BusinessStore(id = "local", businessId = "owner", phone = "1111111",
            operationalStatus = OperationalStatus.PAUSED, pauseReason = "Sin insumos", createdAt = 123,
            operatingHours = defaultWeeklyOperatingHours().map { it.copy(openTime = "12:00", closeTime = "23:00") })
        stores.data.value = ApiResult.Success(listOf(original))
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        try {
            runCurrent()
            model.saveStore("local", "owner", "Nuevo nombre", "Nueva dirección", "-12", "-77", "9999999", StoreStatus.ACTIVE) {}
            runCurrent()
            val saved = requireNotNull(stores.saved)
            assertEquals("9999999", saved.phone)
            assertEquals(original.operationalStatus, saved.operationalStatus)
            assertEquals(original.pauseReason, saved.pauseReason)
            assertEquals(original.operatingHours, saved.operatingHours)
            assertEquals(original.createdAt, saved.createdAt)
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun `recargar no acumula observadores y fallo no se muestra como lista vacia`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores()
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        try {
            runCurrent()
            repeat(3) { model.loadData(); runCurrent() }
            assertEquals(1, stores.active)
            stores.data.value = ApiResult.Failure("Sin conexión")
            runCurrent()
            assertEquals(ManageStoresUiState.Error("Sin conexión"), model.uiState.value)
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun `local ajeno y coordenadas no finitas no se envian al repositorio`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores()
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        try {
            runCurrent()
            model.saveStore("ajeno", "owner", "Local", "Dirección", "-12", "-77", "9999999", StoreStatus.ACTIVE) {}
            model.saveStore("", "owner", "Local", "Dirección", "NaN", "-77", "9999999", StoreStatus.ACTIVE) {}
            runCurrent()
            assertNull(stores.saved)
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }

    // F8 (opción B): datos y estado se informan por separado; la lista (listener) es la fuente de verdad.
    private val inactive = BusinessStore(id = "local", businessId = "owner", name = "Local", status = StoreStatus.INACTIVE)
    private fun partial(uncertain: Boolean, reason: String) = { _: BusinessStore ->
        ApiResult.Failure(reason, StoreStatusNotApplied("local", StoreStatus.ACTIVE, reason, uncertain))
    }

    @Test fun `editar datos y estado con exito total confirma sin estado pendiente`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores().apply { data.value = ApiResult.Success(listOf(inactive)) }
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        var closed = 0
        try {
            runCurrent()
            model.saveStore("local", "owner", "Local", "Dirección", "-12", "-77", "9999999", StoreStatus.ACTIVE) { closed++ }
            runCurrent()
            assertEquals(1, closed)
            assertEquals("Local actualizado con éxito.", model.actionMessage.value)
            assertNull(model.pendingStatus.value)
            assertTrue(stores.statusCalls.isEmpty())
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun `estado rechazado informa datos guardados y no lo presenta como error general`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores().apply {
            data.value = ApiResult.Success(listOf(inactive))
            updateOutcome = partial(uncertain = false, reason = "El negocio no está aprobado; reactiva primero el negocio.")
        }
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        var closed = 0
        try {
            runCurrent()
            model.saveStore("local", "owner", "Nuevo", "Dirección", "-12", "-77", "9999999", StoreStatus.ACTIVE) { closed++ }
            runCurrent()
            assertEquals(1, closed) // los datos sí se guardaron: el diálogo se cierra
            assertEquals("Datos guardados; el cambio de estado no se aplicó: El negocio no está aprobado; reactiva primero el negocio.",
                model.actionMessage.value)
            assertEquals(PendingStoreStatus("local", "Nuevo", StoreStatus.ACTIVE,
                "El negocio no está aprobado; reactiva primero el negocio.", uncertain = false), model.pendingStatus.value)
            // La lista sigue mostrando el estado real (INACTIVE), no el pedido.
            assertEquals(StoreStatus.INACTIVE, (model.uiState.value as ManageStoresUiState.Success).stores.single().status)

            // Reintento rechazado otra vez: sigue pendiente con el nuevo motivo.
            stores.statusResult = ApiResult.Failure("x", StoreStatusNotApplied("local", StoreStatus.ACTIVE, "El estado del local cambió.", false))
            model.retryStoreStatus(); runCurrent()
            assertEquals(listOf("local" to StoreStatus.ACTIVE), stores.statusCalls)
            assertEquals("El estado del local cambió.", model.pendingStatus.value?.reason)
            assertFalse(model.saving.value)
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun `resultado incierto se reintenta solo el estado y la lista refleja el resultado`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores().apply {
            data.value = ApiResult.Success(listOf(inactive))
            updateOutcome = partial(uncertain = true, reason = "No se pudo confirmar el resultado. Reintenta con los mismos datos.")
        }
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        try {
            runCurrent()
            model.saveStore("local", "owner", "Local", "Dirección", "-12", "-77", "9999999", StoreStatus.ACTIVE) {}
            runCurrent()
            assertTrue(model.pendingStatus.value!!.uncertain)
            assertEquals(1, stores.writeCount) // el reintento no vuelve a escribir los datos

            model.retryStoreStatus(); runCurrent()
            assertEquals(listOf("local" to StoreStatus.ACTIVE), stores.statusCalls) // mismo local y estado → mismo operationId en datos
            assertEquals(1, stores.writeCount)
            assertNull(model.pendingStatus.value)
            assertEquals("Local ahora está activo.", model.actionMessage.value)
            stores.data.value = ApiResult.Success(listOf(inactive.copy(status = StoreStatus.ACTIVE))); runCurrent()
            assertEquals(StoreStatus.ACTIVE, (model.uiState.value as ManageStoresUiState.Success).stores.single().status)
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun `si el intento incierto si se aplico la recarga lo resuelve sin reenviar`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores().apply {
            data.value = ApiResult.Success(listOf(inactive))
            updateOutcome = partial(uncertain = true, reason = "No se pudo confirmar el resultado.")
        }
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        try {
            runCurrent()
            model.saveStore("local", "owner", "Local", "Dirección", "-12", "-77", "9999999", StoreStatus.ACTIVE) {}
            runCurrent()
            assertNotNull(model.pendingStatus.value)
            // El listener recarga el local: el servidor sí aplicó el cambio.
            stores.data.value = ApiResult.Success(listOf(inactive.copy(status = StoreStatus.ACTIVE))); runCurrent()
            assertNull(model.pendingStatus.value)
            assertEquals("Local ahora está activo.", model.actionMessage.value)
            model.retryStoreStatus(); runCurrent()
            assertTrue(stores.statusCalls.isEmpty())
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun `si el local pasa a suspendido el reintento de estado se descarta`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores().apply {
            data.value = ApiResult.Success(listOf(inactive))
            updateOutcome = partial(uncertain = true, reason = "No se pudo confirmar el resultado.")
        }
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        try {
            runCurrent()
            model.saveStore("local", "owner", "Local", "Dirección", "-12", "-77", "9999999", StoreStatus.ACTIVE) {}
            runCurrent()
            stores.data.value = ApiResult.Success(listOf(inactive.copy(status = StoreStatus.SUSPENDED))); runCurrent()
            assertNull(model.pendingStatus.value)
            model.retryStoreStatus(); runCurrent()
            assertTrue(stores.statusCalls.isEmpty())
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun `editar local suspendido no permite al propietario reactivarlo`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stores = TestStores()
        stores.data.value = ApiResult.Success(listOf(BusinessStore(id = "local", businessId = "owner", status = StoreStatus.SUSPENDED)))
        val model = ManageStoresViewModel(stores, TestBusinesses(), TestAuth())
        try {
            runCurrent()
            model.saveStore("local", "owner", "Local", "Dirección", "-12", "-77", "9999999", StoreStatus.ACTIVE) {}
            runCurrent()
            assertEquals(StoreStatus.SUSPENDED, stores.saved?.status)
        } finally { model.viewModelScope.cancel(); runCurrent(); Dispatchers.resetMain() }
    }
}

private class TestAuth : AuthRepository {
    override val currentUserFlow = MutableStateFlow<AuthUser?>(AuthUser(uid = "owner", email = "owner@example.com", displayName = "Owner"))
    override suspend fun loginWithEmail(email: String, password: String): ApiResult<AuthUser> = error("unused")
    override suspend fun signUpWithEmail(email: String, password: String, displayName: String): ApiResult<AuthUser> = error("unused")
    override suspend fun signInWithGoogle(idToken: String): ApiResult<AuthUser> = error("unused")
    override suspend fun sendPhoneVerificationCode(activity: Activity, phoneNumber: String): ApiResult<String> = error("unused")
    override suspend fun verifyPhoneCode(verificationId: String, code: String): ApiResult<Unit> = error("unused")
    override suspend fun sendPasswordResetEmail(email: String): ApiResult<Unit> = error("unused")
    override suspend fun resendEmailVerification() = error("unused")
    override suspend fun refreshEmailVerification() = error("unused")
    override suspend fun updateProfile(displayName: String): ApiResult<Unit> = error("unused")
    override suspend fun signOut(): Boolean { currentUserFlow.value = null; return true }
}

private class TestBusinesses : BusinessRepository {
    override fun getBusinessRequest(ownerUid: String) = flowOf(ApiResult.Success<BusinessRequest?>(
        BusinessRequest(id = "owner", ownerUid = "owner", status = BusinessStatus.APPROVED)))
    override fun getAllBusinessRequests(): Flow<ApiResult<List<BusinessRequest>>> = error("unused")
    override suspend fun submitBusinessRequest(request: BusinessRequest): ApiResult<BusinessRequest> = error("unused")
    override suspend fun resubmitBusinessRequest(request: BusinessRequest): ApiResult<BusinessRequest> = error("unused")
    override suspend fun evaluateBusinessRequest(requestId: String, status: BusinessStatus, observations: String?, reviewerEmail: String): ApiResult<Unit> = error("unused")
    override suspend fun suspendBusiness(requestId: String, reason: String, adminEmail: String, businessName: String, ruc: String) = error("unused")
    override suspend fun reactivateBusiness(requestId: String, adminEmail: String, businessName: String, ruc: String): ApiResult<Unit> = error("unused")
    override fun getAuditLogs(): Flow<ApiResult<List<AuditLog>>> = error("unused")
}

private class TestStores : StoreRepository {
    val data = MutableStateFlow<ApiResult<List<BusinessStore>>>(ApiResult.Success(emptyList()))
    var active = 0
    var saved: BusinessStore? = null
    var saveGate: CompletableDeferred<Unit>? = null
    var writeCount = 0
    var writeFailure: String? = null
    override fun getStoresByBusiness(businessId: String) = flow {
        active++
        try { emitAll(data) } finally { active-- }
    }
    override fun getManagersByBusiness(businessId: String) = flowOf(ApiResult.Success(emptyList<StoreManager>()))
    private suspend fun write(store: BusinessStore): ApiResult<BusinessStore> {
        writeCount++
        saveGate?.await()
        writeFailure?.let { return ApiResult.Failure(it) }
        saved = store
        return ApiResult.Success(store)
    }
    override suspend fun createStore(store: BusinessStore) = write(store)
    /** Resultado del repositorio real tras guardar los datos (p. ej. parcial con [StoreStatusNotApplied]). */
    var updateOutcome: ((BusinessStore) -> ApiResult<BusinessStore>)? = null
    override suspend fun updateStore(store: BusinessStore): ApiResult<BusinessStore> =
        write(store).let { written -> updateOutcome?.invoke(store) ?: written }
    val statusCalls = mutableListOf<Pair<String, StoreStatus>>()
    var statusResult: ApiResult<Unit> = ApiResult.Success(Unit)
    override suspend fun setStoreStatus(storeId: String, status: StoreStatus): ApiResult<Unit> {
        statusCalls += storeId to status; return statusResult
    }
    val revoked = mutableListOf<String>()
    var revokeResult: ApiResult<Unit> = ApiResult.Success(Unit)
    override suspend fun revokeManager(businessId: String, email: String): ApiResult<Unit> { revoked += email; return revokeResult }
    val urgentReasons = mutableListOf<String>()
    var urgentResult: ApiResult<Int> = ApiResult.Success(0)
    override suspend fun revokeManagerUrgently(businessId: String, email: String, reason: String): ApiResult<Int> {
        urgentReasons += reason; return urgentResult
    }
    override suspend fun assignManager(manager: StoreManager): ApiResult<StoreManager> = error("unused")
    override fun getStoresForManager(managerEmailOrUid: String): Flow<ApiResult<List<BusinessStore>>> = error("unused")
    override suspend fun updateOperationalStatus(storeId: String, status: OperationalStatus, pauseReason: String?): ApiResult<Unit> = error("unused")
    override suspend fun updateOperatingHours(storeId: String, hours: List<DayOperatingHours>): ApiResult<Unit> = error("unused")
    override suspend fun setAdministrativeStatus(storeId: String, status: StoreStatus, reason: String?): ApiResult<Unit> = error("unused")
}
