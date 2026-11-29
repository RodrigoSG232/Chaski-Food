package com.chaskifood.app.feature.address.presentation

import androidx.lifecycle.SavedStateHandle
import com.chaskifood.app.feature.address.domain.model.AddressCoordinates
import com.chaskifood.app.feature.address.domain.model.AddressDraft

/** Estado pequeño del formulario, no caché del catálogo. Nunca se escribe en logs. */
internal class AddressEditorSavedState(private val handle: SavedStateHandle) {
    fun write(editor: AddressEditorState?) {
        if (editor == null) {
            handle.remove<ArrayList<String>>(KEY)
            return
        }
        handle[KEY] = arrayListOf(
            editor.ownerUid, editor.addressId.orEmpty(), editor.operationId,
            editor.draft.label, editor.draft.addressText, editor.draft.reference,
            editor.draft.instructions, editor.draft.location?.latitude?.toString().orEmpty(),
            editor.draft.location?.longitude?.toString().orEmpty(),
            editor.draft.isLocationConfirmed.toString(), editor.dirty.toString(),
            editor.pendingCreate.toString(), editor.attempted.toString(),
        )
    }

    fun read(): AddressEditorState? {
        val values = handle.get<ArrayList<String>>(KEY) ?: return null
        // 12 values: saved by the previous version (no attempted flag); 13: current.
        if (values.size !in 12..13 || values[0].isBlank() || values[2].isBlank()) return null
        val latitude = values[7].toDoubleOrNull()
        val longitude = values[8].toDoubleOrNull()
        val location = if (latitude != null && longitude != null) {
            AddressCoordinates(latitude, longitude).takeIf { it.isValid }
        } else null
        return AddressEditorState(
            ownerUid = values[0], addressId = values[1].ifEmpty { null }, operationId = values[2],
            draft = AddressDraft(
                label = values[3], addressText = values[4], reference = values[5],
                instructions = values[6], location = location,
                isLocationConfirmed = location != null && values[9] == "true",
            ),
            dirty = values[10] == "true", pendingCreate = values[11] == "true",
            attempted = values.getOrNull(12) == "true",
        )
    }

    /**
     * D-D5: stable ids of pending delete/default operations, keyed by their exact target. SavedStateHandle survives
     * configuration changes and process death while the task is kept; a removed task starts a new operation, which is
     * safe because the server state is re-read before any write and an already-applied change is a no-op target.
     */
    fun operationIdFor(key: String): String {
        val pending = handle.get<ArrayList<String>>(PENDING_OPS) ?: arrayListOf()
        val index = pending.indexOf(key)
        if (index >= 0 && index + 1 < pending.size) return pending[index + 1]
        val id = java.util.UUID.randomUUID().toString()
        handle[PENDING_OPS] = arrayListOf(key, id) // one pending address operation at a time
        return id
    }
    fun completeOperation(key: String) {
        val pending = handle.get<ArrayList<String>>(PENDING_OPS) ?: return
        if (pending.firstOrNull() == key) handle.remove<ArrayList<String>>(PENDING_OPS)
    }

    private companion object { const val KEY = "address_editor_v1"; const val PENDING_OPS = "address_pending_operation_v1" }
}
