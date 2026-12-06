package com.chaskifood.app.feature.dashboardassistant

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.chaskifood.app.core.access.domain.AccessProvenance
import com.chaskifood.app.core.access.domain.AccessSession
import com.chaskifood.app.feature.dashboard.domain.DashboardContext
import com.chaskifood.app.feature.dashboardassistant.data.mapDashboardAnalysis
import com.chaskifood.app.feature.dashboardassistant.domain.*
import com.chaskifood.app.feature.dashboardassistant.presentation.DashboardAssistantViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardAssistantTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val access = FakeAnalysisAccess()
    private val requests = mutableListOf<DashboardAnalysisRequest>()
    private var answer: suspend () -> DashboardAnalysisAnswer = { DashboardAnalysisAnswer("Resumen", 1000) }
    private val repository = object : DashboardAnalysisRepository {
        override suspend fun send(request: DashboardAnalysisRequest): DashboardAnalysisAnswer { requests += request; return answer() }
    }
    @Before fun before() { Dispatchers.setMain(dispatcher) }
    @After fun after() { store.clear(); Dispatchers.resetMain() }
    private fun model() = DashboardAssistantViewModel(repository, access, SavedStateHandle(mapOf(
        "businessId" to "business", "days" to 30, "selectedStoreId" to "store",
    ))).also { store.put("analyst", it) }

    @Test fun `envia el periodo y local seleccionados y reintenta sin duplicar la pregunta`() = runTest {
        val vm = model(); runCurrent()
        answer = { throw DashboardAnalysisUnavailable("Sin conexión", retryable = true) }
        vm.send("Resume mis ventas"); runCurrent()
        assertTrue(vm.state.value.canRetry)
        answer = { DashboardAnalysisAnswer("Ventas del periodo", 1000) }
        vm.retry(); runCurrent()
        assertEquals(requests[0].requestId, requests[1].requestId)
        assertEquals(30, requests[0].days)
        assertEquals("store", requests[0].storeId)
        assertEquals(2, vm.state.value.messages.size)
        assertFalse(vm.state.value.sending)
    }

    @Test fun `revocar permisos limpia la conversacion y descarta una respuesta tardia`() = runTest {
        val gate = CompletableDeferred<DashboardAnalysisAnswer>()
        answer = { withContext(NonCancellable) { gate.await() } }
        val vm = model(); runCurrent()
        vm.send("Analiza mis indicadores"); runCurrent()
        access.context.value = null; runCurrent()
        gate.complete(DashboardAnalysisAnswer("Datos privados antiguos", 1000)); runCurrent()
        assertFalse(vm.state.value.authorized)
        assertTrue(vm.state.value.messages.isEmpty())
        vm.send("Nueva pregunta"); runCurrent()
        assertEquals(1, requests.size)
    }

    @Test fun `rechaza respuestas de otro negocio periodo o con campos inesperados`() {
        val request = DashboardAnalysisRequest("request", access.context.value!!, 30, "store", "Ventas", emptyList())
        val body = mapOf("contractVersion" to 1, "answer" to "Ventas", "businessId" to "business",
            "days" to 30, "storeId" to "store", "generatedAtEpochMillis" to 1000)
        assertEquals("Ventas", mapDashboardAnalysis(body, request).text)
        assertTrue(runCatching { mapDashboardAnalysis(body + ("businessId" to "foreign"), request) }.isFailure)
        assertTrue(runCatching { mapDashboardAnalysis(body + ("days" to 7), request) }.isFailure)
        assertTrue(runCatching { mapDashboardAnalysis(body + ("execute" to "cancel"), request) }.isFailure)
    }
}

private class FakeAnalysisAccess : DashboardAnalysisAccess {
    private val session = AccessSession("owner", 1)
    val context = MutableStateFlow<DashboardContext?>(DashboardContext("owner", 1, "business", 1,
        AccessProvenance(session, 1, 1)))
    override fun current(businessId: String, storeId: String?) = context.value
    override fun observe(businessId: String, storeId: String?) = context
}
