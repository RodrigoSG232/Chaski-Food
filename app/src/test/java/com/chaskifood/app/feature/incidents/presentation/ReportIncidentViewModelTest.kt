package com.chaskifood.app.feature.incidents.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.chaskifood.app.core.media.ImageEncoder
import com.chaskifood.app.feature.incidents.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** HU26: stable report/permit ids, explicit exclusion of failed photos, unknown outcome, matrix of offered types. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReportIncidentViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() { store.clear(); Dispatchers.resetMain() }

    private class Repo : IncidentRepository {
        val permits = mutableListOf<String>(); val reports = mutableListOf<IncidentReport>()
        var reportResult: IncidentResult<Incident> = IncidentResult.Unavailable
        var evidenceEnabled = true
        var permitResult: ((String) -> IncidentResult<UploadPermit>)? = null
        override suspend fun list(reporter: IncidentReporter, orderId: String) = IncidentResult.Ok(IncidentList(emptyList(), evidenceEnabled))
        override suspend fun permit(reporter: IncidentReporter, orderId: String, permitId: String): IncidentResult<UploadPermit> {
            permits += permitId; return permitResult?.invoke(permitId) ?: IncidentResult.Ok(UploadPermit(permitId, 1))
        }
        override suspend fun report(reporter: IncidentReporter, orderId: String, report: IncidentReport): IncidentResult<Incident> {
            reports += report; return reportResult
        }
    }
    private class Uploader : EvidenceUploader {
        val failing = mutableSetOf<String>(); val uploaded = mutableListOf<String>(); val calls = mutableListOf<Pair<String, String>>()
        /** Slots whose FIRST answer is lost (Unavailable) although the server stored the photo. */
        val lostOnce = mutableSetOf<String>()
        var refuseWith: String? = null
        override suspend fun upload(reporter: IncidentReporter, orderId: String, permitId: String, slot: String, jpeg: ByteArray):
            IncidentResult<UploadedEvidence> {
            calls += permitId to slot
            refuseWith?.let { return IncidentResult.Refused(it) }
            if (slot in failing) return IncidentResult.Unavailable
            if (lostOnce.remove(slot)) { uploaded += slot; return IncidentResult.Unavailable }
            if (slot !in uploaded) uploaded += slot
            return IncidentResult.Ok(UploadedEvidence(slot, "h"))
        }
    }
    private val noEncoder = object : ImageEncoder { override fun encode(uri: android.net.Uri) = null }
    private fun model(repo: Repo, up: Uploader, status: String = "COMPLETED", outcome: String = "SUCCESS", storeId: String? = null) =
        ReportIncidentViewModel(repo, up, noEncoder, SavedStateHandle(mapOf("orderId" to "o".repeat(64), "status" to status,
            "outcome" to outcome, "storeId" to storeId))).also { store.put("vm${store.keys().size}", it) }

    @Test fun `offered types follow the order state and actor`() = runTest {
        assertTrue(IncidentType.MISSING_ITEMS in model(Repo(), Uploader()).state.value.offered)
        assertFalse(IncidentType.MISSING_ITEMS in model(Repo(), Uploader(), outcome = "UNSUCCESSFUL").state.value.offered)
        assertEquals(listOf(IncidentType.PICKUP_PROBLEM, IncidentType.OTHER), model(Repo(), Uploader(), "PREPARING", "", "store-1").state.value.offered)
    }

    @Test fun `description limits apply after trimming for every allowed reason`() = runTest {
        val repo = Repo()
        val vm = model(repo, Uploader()); runCurrent()
        for (type in listOf(IncidentType.MISSING_ITEMS, IncidentType.OTHER)) {
            vm.selectType(type)
            for ((length, enabled) in listOf(0 to false, 9 to false, 10 to true, 500 to true, 501 to false)) {
                vm.describe("  " + "x".repeat(length) + "  ")
                assertEquals("$type with $length characters", enabled, vm.state.value.canSend)
            }
        }
        vm.send(); runCurrent()
        assertTrue(repo.reports.isEmpty())
    }

    @Test fun `a failed photo blocks sending until the user excludes it explicitly`() = runTest {
        val repo = Repo().apply { reportResult = IncidentResult.Ok(Incident("i", "o", IncidentType.OTHER, IncidentStatus.OPEN, "d", ReporterRole.BUYER, 1, null, 1)) }
        val up = Uploader().apply { failing += "2" }
        val vm = model(repo, up); runCurrent()
        vm.selectType(IncidentType.OTHER); vm.describe("Faltó una bebida")
        vm.addEncodedPhoto(byteArrayOf(1)); vm.addEncodedPhoto(byteArrayOf(2)); vm.addEncodedPhoto(byteArrayOf(3)); vm.addEncodedPhoto(byteArrayOf(4))
        assertEquals(3, vm.state.value.photos.size) // a fourth photo has no slot
        vm.send(); runCurrent()
        assertTrue(repo.reports.isEmpty()); assertEquals(listOf("2"), vm.state.value.failedPhotos.map { it.slot })
        vm.exclude("2"); vm.send(); runCurrent()
        assertEquals(listOf("1", "3"), repo.reports.single().slots)
        assertEquals(1, repo.permits.distinct().size) // the same permit across both attempts
        assertTrue(vm.state.value.confirmed != null)
    }

    @Test fun `an unknown outcome keeps the same operation id and never claims failure`() = runTest {
        val repo = Repo(); val vm = model(repo, Uploader()); runCurrent()
        vm.selectType(IncidentType.OTHER); vm.describe("Descripción suficiente"); vm.send(); runCurrent()
        assertTrue(vm.state.value.uncertain); assertNull(vm.state.value.confirmed)
        vm.send(); runCurrent()
        assertEquals(1, repo.reports.map { it.operationId }.distinct().size)
        assertTrue(repo.permits.isEmpty()) // no photos: no permit is requested
    }

    @Test fun `a lost upload answer is retried with the same photo, slot and permit`() = runTest {
        val repo = Repo().apply { reportResult = IncidentResult.Ok(Incident("i", "o", IncidentType.OTHER, IncidentStatus.OPEN, "d", ReporterRole.BUYER, 1, null, 1)) }
        val up = Uploader().apply { lostOnce += "1" }
        val vm = model(repo, up); runCurrent()
        vm.selectType(IncidentType.OTHER); vm.describe("Faltó una bebida"); vm.addEncodedPhoto(byteArrayOf(1))
        vm.send(); runCurrent()
        assertEquals(2, up.calls.size); assertEquals(1, up.calls.distinct().size)
        assertEquals(listOf("1"), repo.reports.single().slots)
    }

    @Test fun `photos are hidden when the backend disables them and a mid-flow switch never sends silently`() = runTest {
        val off = model(Repo().apply { evidenceEnabled = false }, Uploader()); runCurrent()
        off.addEncodedPhoto(byteArrayOf(1))
        assertFalse(off.state.value.evidenceEnabled); assertTrue(off.state.value.photos.isEmpty())

        val repo = Repo(); val up = Uploader().apply { refuseWith = EVIDENCE_DISABLED }
        val vm = model(repo, up); runCurrent()
        vm.selectType(IncidentType.OTHER); vm.describe("Descripción suficiente"); vm.addEncodedPhoto(byteArrayOf(1))
        vm.send(); runCurrent()
        assertTrue(repo.reports.isEmpty()); assertFalse(vm.state.value.evidenceEnabled); assertTrue(vm.state.value.photos.isEmpty())
        vm.send(); runCurrent()
        assertTrue(repo.reports.single().slots.isEmpty()); assertNull(repo.reports.single().permitId)
    }

    @Test fun `the description survives in SavedStateHandle`() = runTest {
        val handle = SavedStateHandle(mapOf("orderId" to "o".repeat(64), "status" to "COMPLETED", "outcome" to "SUCCESS"))
        ReportIncidentViewModel(Repo(), Uploader(), noEncoder, handle).also { store.put("a", it) }.describe("Nota en curso")
        val again = ReportIncidentViewModel(Repo(), Uploader(), noEncoder, handle).also { store.put("b", it) }
        assertEquals("Nota en curso", again.state.value.description)
    }
}
