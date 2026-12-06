package com.chaskifood.app.feature.assistant.presentation

import org.junit.Assert.*
import org.junit.Test

class SumacMessageFormatTest {
    @Test fun `separa titulos parrafos y listas conservando los precios y el orden`() {
        val blocks = sumacTextBlocks("""
            Opciones para ti
            1. **¼ de Pollo**
               por S/ 10.00.
            2. Chicha morada por S/ 8.00.

            Por qué te las recomiendo
            Son opciones dentro del presupuesto que indicaste.
        """.trimIndent())
        assertEquals(SumacTextKind.HEADING, blocks[0].kind)
        assertEquals("1.", blocks[1].marker)
        assertEquals("**¼ de Pollo** por S/ 10.00.", blocks[1].text)
        assertEquals("2.", blocks[2].marker)
        assertEquals("Chicha morada por S/ 8.00.", blocks[2].text)
        assertEquals(SumacTextKind.HEADING, blocks[3].kind)
        assertEquals("¡Hola! ¿Qué se te antoja?", sumacTextBlocks("¡Hola! ¿Qué se te antoja?").single().text)
    }

    @Test fun `resalta nombres y valores sin modificar el contenido ni mostrar marcas de negrita`() {
        val raw = "🍗 **Prueba** ¼ de Pollo en Los Pollos Hermanos por S/ 10.00, a 2.4 km."
        val result = sumacEmphasis(raw, listOf("¼ de Pollo", "Los Pollos Hermanos"))
        assertEquals(raw.replace("**", ""), result.text)
        val highlighted = result.ranges.map { result.text.substring(it) }
        assertTrue(highlighted.containsAll(listOf("Prueba", "¼ de Pollo", "Los Pollos Hermanos", "S/ 10.00", "2.4 km")))
        assertFalse(result.text.contains("**"))
    }
}
