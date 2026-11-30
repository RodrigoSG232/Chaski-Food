package com.chaskifood.app.feature.catalog.data

import com.chaskifood.app.feature.search.data.offerProduct
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WholePrepTimeMinutesTest {

    @Test
    fun `acepta enteros de Firestore y descarta decimales o no numeros`() {
        assertEquals(12, wholePrepTimeMinutes(12L))
        assertEquals(12, wholePrepTimeMinutes(12.0))
        assertNull(wholePrepTimeMinutes(12.5))
        assertNull(wholePrepTimeMinutes(Double.NaN))
        assertNull(wholePrepTimeMinutes("12"))
        assertNull(wholePrepTimeMinutes(null))
    }

    @Test
    fun `exige el rango 1 a 1440 ademas de entero`() {
        assertEquals(1, wholePrepTimeMinutes(1L))
        assertEquals(1440, wholePrepTimeMinutes(1440.0))
        assertNull(wholePrepTimeMinutes(0L))
        assertNull(wholePrepTimeMinutes(-5L))
        assertNull(wholePrepTimeMinutes(1441L))
        assertNull(wholePrepTimeMinutes(Long.MAX_VALUE))
        assertNull(wholePrepTimeMinutes(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `la oferta publica descarta un producto con tiempo fuera de rango o ausente`() {
        val data = mapOf<String, Any>("businessId" to "b", "categoryId" to "c", "name" to "P", "price" to 10.0,
            "isActive" to true)

        assertNull(offerProduct("p", data))
        assertNull(offerProduct("p", data + ("prepTimeMinutes" to 0L)))
        assertNull(offerProduct("p", data + ("prepTimeMinutes" to 1441L)))
        assertEquals(1440, offerProduct("p", data + ("prepTimeMinutes" to 1440L))?.prepTimeMinutes)
    }

    @Test
    fun `la oferta publica descarta un producto con tiempo de preparacion no entero`() {
        val data = mapOf<String, Any>("businessId" to "b", "categoryId" to "c", "name" to "P", "price" to 10.0,
            "isActive" to true, "prepTimeMinutes" to 12.5)

        assertNull(offerProduct("p", data))
        assertEquals(12, offerProduct("p", data + ("prepTimeMinutes" to 12L))?.prepTimeMinutes)
    }
}
