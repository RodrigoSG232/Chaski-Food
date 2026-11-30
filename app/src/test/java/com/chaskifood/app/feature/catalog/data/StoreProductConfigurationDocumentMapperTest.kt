package com.chaskifood.app.feature.catalog.data

import com.chaskifood.app.feature.catalog.domain.StoreProductAvailability
import com.chaskifood.app.feature.catalog.domain.StoreProductConfiguration
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreProductConfigurationDocumentMapperTest {

    @Test
    fun `serializa identidad precio disponibilidad y fecha sin uid del editor`() {
        val fields = StoreProductConfigurationDocumentMapper.toFields(configuration())

        assertEquals(
            setOf("businessId", "storeId", "productId", "price", "availability", "updatedAt", "showInPromotions"),
            fields.keys,
        )
        assertEquals(12.50, fields["price"])
        assertEquals("OUT_OF_STOCK", fields["availability"])
        assertEquals(false, fields["showInPromotions"])
        assertEquals(FieldValue.serverTimestamp(), fields["updatedAt"])
    }

    @Test
    fun `el registro privado del editor tiene solo identidad, ultimo editor y fecha del servidor`() {
        val fields = StoreProductConfigurationDocumentMapper.toEditorFields(configuration(), "editor-ficticio")

        assertEquals(setOf("configId", "storeId", "businessId", "lastEditorUid", "updatedAt"), fields.keys)
        assertEquals("store-1_product-1", fields["configId"])
        assertEquals("editor-ficticio", fields["lastEditorUid"])
        assertEquals(FieldValue.serverTimestamp(), fields["updatedAt"])
        assertThrows(IllegalArgumentException::class.java) {
            StoreProductConfigurationDocumentMapper.toEditorFields(configuration(), " ")
        }
    }

    @Test
    fun `la actualizacion retira el updatedBy legado`() {
        val fields = StoreProductConfigurationDocumentMapper.toUpdateFields(configuration())

        assertEquals(FieldValue.delete(), fields["updatedBy"])
        assertEquals(FieldValue.serverTimestamp(), fields["updatedAt"])
    }

    @Test
    fun `acepta documentos sin updatedBy y documentos legados con updatedBy`() {
        assertEquals(configuration(), StoreProductConfigurationDocumentMapper.fromDocument(
            "store-1_product-1", document() - "updatedBy"))
        assertEquals(configuration(), StoreProductConfigurationDocumentMapper.fromDocument(
            "store-1_product-1", document() + ("updatedBy" to "legacy-user")))
    }

    @Test
    fun `restaura una configuracion valida`() {
        val configuration = StoreProductConfigurationDocumentMapper.fromDocument("store-1_product-1", document())

        assertEquals(configuration(), configuration)
        assertEquals(true, StoreProductConfigurationDocumentMapper.fromDocument(
            "store-1_product-1", document() + ("showInPromotions" to true)).showInPromotions)
    }

    @Test
    fun `restaura configuraciones sembradas sin perder el contrato funcional`() {
        val seeded = document() + mapOf(
            "seedNamespace" to "marketplace-demo",
            "seedVersion" to 1L,
            "environment" to "PERMANENT_DEMO",
            "showInPromotions" to true,
        )

        val configuration = StoreProductConfigurationDocumentMapper.fromDocument("store-1_product-1", seeded)

        assertEquals(configuration().copy(showInPromotions = true), configuration)
    }

    @Test
    fun `rechaza documento cuyo id no corresponde a local y producto`() {
        assertThrows(IllegalArgumentException::class.java) {
            StoreProductConfigurationDocumentMapper.fromDocument("otro-id", document())
        }
    }

    @Test
    fun `rechaza disponibilidad precio auditoria o campos desconocidos`() {
        val invalidDocuments = listOf(
            document() + ("availability" to "UNKNOWN"),
            document() + ("price" to 10.999),
            document() + ("updatedBy" to ""),
            document() + ("updatedBy" to 7L),
            document() + ("updatedAt" to null),
            document() + ("extra" to true),
            document() + ("showInPromotions" to "yes"),
            document() + ("seedNamespace" to "marketplace-demo"),
            document() + mapOf("seedNamespace" to "otro", "seedVersion" to 1L,
                "environment" to "PERMANENT_DEMO"),
            document() + mapOf("seedNamespace" to "marketplace-demo", "seedVersion" to 2L,
                "environment" to "PERMANENT_DEMO"),
            document() + mapOf("seedNamespace" to "marketplace-demo", "seedVersion" to 1L,
                "environment" to "PRODUCTION"),
        )

        invalidDocuments.forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) {
                StoreProductConfigurationDocumentMapper.fromDocument("store-1_product-1", invalid)
            }
        }
    }

    @Test
    fun `solo acepta local y producto del negocio configurado`() {
        requireConfigurationRelationships(configuration(), "business-1", "business-1")

        val wrongStore = assertThrows(IllegalStateException::class.java) {
            requireConfigurationRelationships(configuration(), "business-2", "business-1")
        }
        val wrongProduct = assertThrows(IllegalStateException::class.java) {
            requireConfigurationRelationships(configuration(), "business-1", "business-2")
        }
        assertTrue(wrongStore.message!!.contains("local", ignoreCase = true))
        assertTrue(wrongProduct.message!!.contains("producto", ignoreCase = true))
    }

    private fun configuration() = StoreProductConfiguration(
        businessId = "business-1",
        storeId = "store-1",
        productId = "product-1",
        price = 12.50,
        availability = StoreProductAvailability.OUT_OF_STOCK,
    )

    private fun document(): Map<String, Any?> = mapOf(
        "businessId" to "business-1",
        "storeId" to "store-1",
        "productId" to "product-1",
        "price" to 12.50,
        "availability" to "OUT_OF_STOCK",
        "updatedAt" to Timestamp(1, 0),
    )
}
