package com.chaskifood.app.feature.catalog.data

import com.chaskifood.app.feature.catalog.domain.StoreProductAvailability
import com.chaskifood.app.feature.catalog.domain.StoreProductConfiguration
import com.chaskifood.app.feature.catalog.domain.isValid
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue

internal object StoreProductConfigurationDocumentMapper {
    private val fields = setOf(
        "businessId",
        "storeId",
        "productId",
        "price",
        "availability",
        "updatedAt",
    )
    private const val promotionField = "showInPromotions"
    /**
     * N1: `updatedBy` (UID del editor) ya no se escribe porque el documento es público para compradores.
     * Las reglas ya rechazan crearlo o conservarlo; se sigue aceptando en lectura solo mientras queden documentos
     * legados sin migrar (functions/test/maintenance/migrateStoreProductConfigEditors.cjs).
     */
    private const val legacyEditorField = "updatedBy"
    private val seedFields = setOf("seedNamespace", "seedVersion", "environment")

    fun fromDocument(id: String, data: Map<String, Any?>): StoreProductConfiguration {
        require(data.keys.containsAll(fields) &&
            (data.keys - fields).all { it == promotionField || it == legacyEditorField || it in seedFields }) {
            "La configuración del producto tiene campos inválidos."
        }
        val presentSeedFields = data.keys.intersect(seedFields)
        require(presentSeedFields.isEmpty() ||
            (presentSeedFields == seedFields &&
                data["seedNamespace"] == "marketplace-demo" &&
                (data["seedVersion"] as? Number)?.toDouble() == 1.0 &&
                data["environment"] in setOf("DEMO", "PERMANENT_DEMO"))) {
            "La configuración del producto tiene metadatos de prueba inválidos."
        }
        val configuration = StoreProductConfiguration(
            businessId = data["businessId"] as? String ?: invalidDocument(),
            storeId = data["storeId"] as? String ?: invalidDocument(),
            productId = data["productId"] as? String ?: invalidDocument(),
            price = (data["price"] as? Number)?.toDouble() ?: invalidDocument(),
            availability = (data["availability"] as? String)?.let {
                runCatching { StoreProductAvailability.valueOf(it) }.getOrNull()
            } ?: invalidDocument(),
            showInPromotions = if (promotionField in data) {
                data[promotionField] as? Boolean ?: invalidDocument()
            } else false,
        )
        require(configuration.id == id && configuration.isValid()) {
            "La configuración del producto no es válida."
        }
        require(data["updatedAt"] is Timestamp &&
            (legacyEditorField !in data || (data[legacyEditorField] as? String).isNullOrBlank().not())) {
            "La configuración del producto no tiene auditoría válida."
        }
        return configuration
    }

    /** Campos para crear la configuración; no incluye la identidad del editor (N1). */
    fun toFields(
        configuration: StoreProductConfiguration,
    ): Map<String, Any> {
        require(configuration.isValid()) { "Revisa el local, producto y precio." }
        return mapOf(
            "businessId" to configuration.businessId,
            "storeId" to configuration.storeId,
            "productId" to configuration.productId,
            "price" to configuration.price,
            "availability" to configuration.availability.name,
            promotionField to configuration.showInPromotions,
            "updatedAt" to FieldValue.serverTimestamp(),
        )
    }

    /** Campos para actualizar: además retira el `updatedBy` legado del documento público (N1). */
    fun toUpdateFields(configuration: StoreProductConfiguration): Map<String, Any> =
        toFields(configuration) + (legacyEditorField to FieldValue.delete())

    /**
     * Registro privado `store_product_config_editors/{configId}` (N1 opción B): solo el último editor, sin historial.
     * Debe escribirse en la misma transacción que la configuración (las reglas lo verifican con getAfter).
     */
    fun toEditorFields(configuration: StoreProductConfiguration, editorUid: String): Map<String, Any> {
        require(configuration.isValid()) { "Revisa el local, producto y precio." }
        require(editorUid.isNotBlank()) { "Inicia sesión para continuar." }
        return mapOf(
            "configId" to configuration.id,
            "storeId" to configuration.storeId,
            "businessId" to configuration.businessId,
            "lastEditorUid" to editorUid,
            "updatedAt" to FieldValue.serverTimestamp(),
        )
    }

    private fun invalidDocument(): Nothing =
        throw IllegalArgumentException("La configuración del producto está incompleta.")
}

internal fun requireConfigurationRelationships(
    configuration: StoreProductConfiguration,
    storeBusinessId: String?,
    productBusinessId: String?,
) {
    check(storeBusinessId == configuration.businessId) { "El local no pertenece al negocio." }
    check(productBusinessId == configuration.businessId) { "El producto no pertenece al negocio." }
}
