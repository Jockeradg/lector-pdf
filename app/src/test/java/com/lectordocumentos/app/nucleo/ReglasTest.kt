package com.lectordocumentos.app.nucleo

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId

class ReglasTest {
    @Test fun `detecta la cabecera solo en los primeros 1024 bytes`() {
        assertTrue(tieneCabeceraPdf("%PDF-1.7".toByteArray()))
        assertTrue(tieneCabeceraPdf(ByteArray(1019) + "%PDF-".toByteArray()))
        assertFalse(tieneCabeceraPdf(ByteArray(1020) + "%PDF-".toByteArray()))
        assertFalse(tieneCabeceraPdf("%PDF".toByteArray()))
        assertFalse(tieneCabeceraPdf(ByteArray(0)))
        assertFalse(tieneCabeceraPdf("%PDF-1.7".toByteArray(), longitud = 3))
    }

    @Test fun `limpia nombres hostiles`() {
        assertEquals("c.pdf", limpiarNombre("../../a/c.pdf"))
        assertEquals("b.pdf", limpiarNombre("a\\b.pdf"))
        assertEquals("fac tura.pdf", limpiarNombre(" fac\n\u0000tura.pdf "))
        assertFalse(limpiarNombre("a\u202Efdp.exe")!!.contains('\u202E'))
        assertEquals("Año ñandú (1).pdf", limpiarNombre("Año ñandú (1).pdf"))
        listOf(null, "", "  ", "..", "a/").forEach { assertNull(limpiarNombre(it)) }
    }

    @Test fun `acorta nombres largos conservando la extension`() {
        val corto = limpiarNombre("x".repeat(500) + ".pdf")!!
        assertEquals(150, corto.length)
        assertTrue(corto.endsWith("….pdf"))
    }

    @Test fun `solo acepta contenido de otras apps`() {
        val yo = "com.lectordocumentos.app"
        assertTrue(esOrigenPermitido("content", "com.google.android.apps.docs.storage", yo))
        assertTrue(esOrigenPermitido("content", "com.lectordocumentos.aplicacion", yo))
        assertFalse(esOrigenPermitido("file", null, yo))
        assertFalse(esOrigenPermitido("https", "ejemplo.com", yo))
        assertFalse(esOrigenPermitido("content", "$yo.archivos", yo))
        assertFalse(esOrigenPermitido("content", "0@$yo.archivos", yo))
        assertFalse(esOrigenPermitido("content", null, yo))
    }

    @Test fun `reintenta los cortes y pasa la huella dudosa`() = runTest {
        val huellas = mutableListOf<String?>()
        val resultado = conReintentos(listOf(400L, 1_500L)) { huella ->
            huellas += huella
            when (huellas.size) {
                1 -> throw CopiaIncompleta("abc")
                2 -> throw IOException("corte")
                else -> "bien"
            }
        }
        assertEquals("bien", resultado)
        assertEquals(listOf(null, "abc", null), huellas)
    }

    @Test fun `se rinde tras los reintentos y no repite otros errores`() = runTest {
        var intentos = 0
        try {
            conReintentos(listOf(1L, 1L)) { intentos++; throw IOException("corte") }
            fail()
        } catch (_: IOException) {
        }
        assertEquals(3, intentos)
        try {
            conReintentos(listOf(1L, 1L)) { intentos++; throw ErrorImportacion("no es PDF") }
            fail()
        } catch (_: ErrorImportacion) {
        }
        assertEquals(4, intentos)
    }

    @Test fun `fechas y tamanos en espanol`() {
        val zona = ZoneId.of("UTC")
        fun ms(texto: String) = LocalDateTime.parse(texto).atZone(zona).toInstant().toEpochMilli()
        val ahora = ms("2026-12-29T16:00:00")
        fun fecha(texto: String) = fechaRelativa(ms(texto), ahora, zona)
        assertEquals("Ahora mismo", fecha("2026-12-29T15:59:30"))
        assertEquals("Ahora mismo", fecha("2026-12-29T16:00:30"))
        assertEquals("Hace 5 min", fecha("2026-12-29T15:55:00"))
        assertEquals("Hoy, 9:05", fecha("2026-12-29T09:05:00"))
        assertEquals("Ayer, 23:30", fecha("2026-12-28T23:30:00"))
        assertEquals("Hace 3 días", fecha("2026-12-26T10:00:00"))
        assertTrue(fecha("2026-03-12T10:00:00").startsWith("12 mar"))
        assertTrue(fecha("2025-03-12T10:00:00").endsWith("2025"))
        assertEquals("900 B", tamanoLegible(900))
        assertEquals("1,2 MB", tamanoLegible(1_200_000))
    }
}
