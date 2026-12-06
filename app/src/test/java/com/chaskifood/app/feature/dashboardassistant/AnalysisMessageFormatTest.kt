package com.chaskifood.app.feature.dashboardassistant

import com.chaskifood.app.feature.dashboardassistant.presentation.*
import org.junit.Assert.*
import org.junit.Test

class AnalysisMessageFormatTest {
    @Test fun `separa el resumen y conserva cifras y continuaciones de vinetas`() {
        val sections = analysisSections("""
            Resumen de tu negocio
            Registraste S/ 240.00 en ventas de 12 pedidos.

            Productos destacados
            • Más vendido: ¼ de pollo,
              con 18 unidades.

            Cómo va la operación
            • Preparación: aún no hay suficientes tiempos registrados.

            Qué puedes revisar
            Revisa los motivos de los rechazos.
        """.trimIndent())
        assertEquals(listOf(AnalysisSectionKind.SUMMARY, AnalysisSectionKind.PRODUCTS,
            AnalysisSectionKind.OPERATIONS, AnalysisSectionKind.ADVICE), sections.map { it.kind })
        assertEquals("Registraste S/ 240.00 en ventas de 12 pedidos.", sections.first().paragraphs.single().text)
        assertEquals("Más vendido: ¼ de pollo, con 18 unidades.", sections[1].paragraphs.single().text)
        assertTrue(sections[1].paragraphs.single().bullet)
        assertFalse(sections.last().paragraphs.single().bullet)
    }

    @Test fun `admite respuestas anteriores y mantiene una pregunta puntual en un solo bloque`() {
        val legacy = analysisSections("📊 **Resumen**\nVentas: S/ 25.00\n\nLo más importante:\n• 2 pedidos\n\nQué puedes revisar\nRevisa los rechazos.")
        assertEquals(3, legacy.size)
        assertEquals(AnalysisSectionKind.HIGHLIGHTS, legacy[1].kind)
        val direct = analysisSections("Tu producto más vendido fue ¼ de pollo, con 18 unidades.")
        assertEquals(1, direct.size)
        assertNull(direct.single().title)
        assertEquals("Tu producto más vendido fue ¼ de pollo, con 18 unidades.", direct.single().paragraphs.single().text)
        assertEquals("Resumen", analysisSections("Resumen").single().paragraphs.single().text)
    }

    @Test fun `identifica importes cantidades y tiempos para resaltarlos sin alterar el texto`() {
        val text = "Ventas: S/ 1,250.00 · 12 pedidos · preparación: 1 min 30 s."
        val highlights = analysisFigureRanges(text).map { text.substring(it) }
        assertTrue(highlights.contains("S/ 1,250.00"))
        assertTrue(highlights.contains("12 pedidos"))
        assertTrue(highlights.contains("1 min"))
        assertTrue(highlights.contains("30 s"))
    }
}
