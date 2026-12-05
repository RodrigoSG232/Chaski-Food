package com.chaskifood.app.feature.business.presentation

import com.chaskifood.app.feature.business.domain.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AdminAccessConflictsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val order = AffectedOrder("o1", "s1", "PREPARING")
    private fun assignment(id: String, waiting: List<AffectedOrder> = emptyList()) =
        ConflictAssignment(id, "b-$id", "Negocio $id", "APPROVED", listOf("s1"), waiting.size + 1, waiting.size, waiting)
    private val detail = AccessConflictDetail("email_x", "dual@example.test", "abc***xyz", 7, "Propio", "APPROVED",
        listOf(assignment("a1", listOf(order)), assignment("a2")))

    private inner class Repo : AccessConflictRepository {
        val pages = ArrayDeque<AccessConflictPage>()
        var listError: Exception? = null
        var detailValue: () -> AccessConflictDetail = { detail }
        val requests = mutableListOf<ResolveConflictRequest>()
        var resolveGate: CompletableDeferred<Unit>? = null
        var outcome: () -> ResolveConflictOutcome = { ResolveConflictOutcome.Resolved(false, emptyList(), 0) }
        val cursors = mutableListOf<String?>()
        override suspend fun list(cursor: String?, limit: Int): AccessConflictPage {
            cursors += cursor; listError?.let { throw it }; return pages.removeFirstOrNull() ?: AccessConflictPage(emptyList(), null)
        }
        override suspend fun detail(conflictId: String) = detailValue()
        override suspend fun resolve(request: ResolveConflictRequest): ResolveConflictOutcome {
            requests += request; resolveGate?.await(); return outcome()
        }
    }
    private val repo = Repo()
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }
    private fun summary(id: String) = AccessConflictSummary(id, "$id@example.test", "***", "N", "APPROVED", 1, ConflictAttention.REQUIRED)

    @Test fun `listado error y paginacion con cursor aun con pagina vacia`() = runTest(dispatcher) {
        repo.listError = AccessConflictFailure("SERVICE_UNAVAILABLE")
        val vm = AdminAccessConflictsViewModel(repo); advanceUntilIdle()
        assertNotNull(vm.state.value.listError); assertFalse(vm.state.value.listLoading)
        repo.listError = null
        repo.pages += AccessConflictPage(emptyList(), "c1"); repo.pages += AccessConflictPage(listOf(summary("x")), null)
        vm.refreshList(); advanceUntilIdle()
        assertTrue(vm.state.value.items.isEmpty()); assertEquals("c1", vm.state.value.nextCursor)
        vm.loadMore(); advanceUntilIdle()
        assertEquals(listOf("x"), vm.state.value.items.map { it.conflictId }); assertNull(vm.state.value.nextCursor)
        assertEquals("c1", repo.cursors.last())
    }

    @Test fun `motivo invalido y pedidos sin confirmar deshabilitan confirmar`() = runTest(dispatcher) {
        val vm = AdminAccessConflictsViewModel(repo); advanceUntilIdle()
        vm.openConflict("email_x"); advanceUntilIdle()
        assertFalse(vm.state.value.canConfirm)
        vm.selectAssignment("a1"); vm.openDialog(); vm.updateReason("corto")
        assertFalse(vm.state.value.canConfirm)
        vm.updateReason("Motivo suficientemente largo")
        assertTrue(vm.state.value.requiresAcknowledgement); assertFalse(vm.state.value.canConfirm)
        vm.setAcknowledged(true); assertTrue(vm.state.value.canConfirm)
        vm.updateReason("x".repeat(301)); assertFalse(vm.state.value.canConfirm)
        vm.selectAssignment("a2"); vm.updateReason("Motivo suficientemente largo")
        assertFalse(vm.state.value.requiresAcknowledgement); assertTrue(vm.state.value.canConfirm)
    }

    @Test fun `doble envio se ignora y el 409 muestra la lista actual del servidor`() = runTest(dispatcher) {
        val vm = AdminAccessConflictsViewModel(repo); advanceUntilIdle()
        vm.openConflict("email_x"); advanceUntilIdle()
        vm.selectAssignment("a2"); vm.openDialog(); vm.updateReason("Motivo suficientemente largo")
        val gate = CompletableDeferred<Unit>(); repo.resolveGate = gate
        repo.outcome = { ResolveConflictOutcome.ConfirmationRequired(listOf(order)) }
        vm.confirm(); advanceUntilIdle(); vm.confirm(); advanceUntilIdle()
        assertTrue(vm.state.value.processing); assertEquals(1, repo.requests.size)
        assertFalse(repo.requests.single().acknowledgeOrdersNeedingAttention)
        gate.complete(Unit); advanceUntilIdle()
        assertFalse(vm.state.value.processing); assertTrue(vm.state.value.dialogOpen)
        assertEquals(listOf(order), vm.state.value.pendingOrders); assertFalse(vm.state.value.canConfirm)
        repo.resolveGate = null; repo.outcome = { ResolveConflictOutcome.Resolved(true, listOf(order), 1) }
        vm.setAcknowledged(true); vm.confirm(); advanceUntilIdle()
        assertTrue(repo.requests.last().acknowledgeOrdersNeedingAttention); assertEquals(7L, repo.requests.last().expectedRevision)
        assertEquals(ConflictResolutionResult(true, 1, listOf(order)), vm.state.value.result)
        assertFalse(vm.state.value.dialogOpen)
    }

    @Test fun `resultado refresca listado y detalle y conflicto resuelto sin detalle no es error`() = runTest(dispatcher) {
        val vm = AdminAccessConflictsViewModel(repo); advanceUntilIdle()
        vm.openConflict("email_x"); advanceUntilIdle()
        vm.selectAssignment("a2"); vm.openDialog(); vm.updateReason("Motivo suficientemente largo")
        val before = repo.cursors.size
        repo.detailValue = { throw AccessConflictFailure("CONFLICT_NOT_FOUND") }
        vm.confirm(); advanceUntilIdle()
        assertEquals(before + 1, repo.cursors.size)
        assertEquals(false, vm.state.value.result?.conflictRemaining)
        assertNull(vm.state.value.detailError); assertNull(vm.state.value.detail)
    }

    @Test fun `respuesta perdida conserva dialogo para reintentar los mismos datos`() = runTest(dispatcher) {
        val vm = AdminAccessConflictsViewModel(repo); advanceUntilIdle()
        vm.openConflict("email_x"); advanceUntilIdle()
        vm.selectAssignment("a2"); vm.openDialog(); vm.updateReason("Motivo suficientemente largo")
        repo.outcome = { throw AccessConflictFailure("RESULT_UNCERTAIN", true) }
        vm.confirm(); advanceUntilIdle()
        assertTrue(vm.state.value.dialogOpen); assertNotNull(vm.state.value.resolveError)
        repo.outcome = { ResolveConflictOutcome.Resolved(false, emptyList(), 0) }
        vm.confirm(); advanceUntilIdle()
        assertEquals(repo.requests[0], repo.requests[1])
    }
}
