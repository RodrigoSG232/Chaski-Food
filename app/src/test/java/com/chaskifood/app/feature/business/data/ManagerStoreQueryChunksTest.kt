package com.chaskifood.app.feature.business.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ManagerStoreQueryChunksTest {

    @Test
    fun `agrupa los locales asignados por negocio sin mezclar negocios`() {
        val chunks = managerStoreQueryChunks(listOf(
            "business-b" to listOf("store-3"),
            "business-a" to listOf("store-1", "store-2"),
            "business-a" to listOf("store-2"),
        ))

        assertEquals(listOf(
            "business-a" to listOf("store-1", "store-2"),
            "business-b" to listOf("store-3"),
        ), chunks)
    }

    @Test
    fun `divide en bloques de diez e ignora negocios o ids vacios`() {
        val ids = (1..11).map { "store-$it" }
        val chunks = managerStoreQueryChunks(listOf(
            "business-a" to ids + "",
            "" to listOf("huerfano"),
            "business-c" to emptyList(),
        ))

        assertEquals(listOf("business-a" to ids.take(10), "business-a" to ids.drop(10)), chunks)
    }
}
