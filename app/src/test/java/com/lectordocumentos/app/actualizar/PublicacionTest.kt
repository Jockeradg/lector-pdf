package com.lectordocumentos.app.actualizar

import com.lectordocumentos.app.R
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicacionTest {
    private val hash = "ab".repeat(32)
    private val descargas = "https://github.com/ejemplo/lector/releases/download/v1.2.0"

    private fun adjunto(nombre: String, url: String = "$descargas/$nombre", tamano: Long = 5000) =
        """{"name":"$nombre","size":$tamano,"browser_download_url":"$url"}"""

    private fun json(
        etiqueta: String = "v1.2.0",
        notas: String = "\"Mejoras\"",
        adjuntos: List<String> = listOf(adjunto("lector-1.2.0.apk"), adjunto("lector-1.2.0.apk.sha256", tamano = 80)),
    ) = """{"tag_name":"$etiqueta","body":$notas,"assets":[${adjuntos.joinToString()}]}"""

    private fun comprobarError(mensaje: Int, bloque: () -> Unit) =
        assertEquals(mensaje, assertThrows(ErrorActualizar::class.java) { bloque() }.mensaje)

    @Test fun `compara versiones por numeros`() {
        assertTrue(esPosterior("1.10.0", "1.9.9"))
        assertTrue(esPosterior("2.0", "1.99.99"))
        assertTrue(esPosterior("1.0.0.1", "1.0.0"))
        assertFalse(esPosterior("1.0", "1.0.0"))
        assertFalse(esPosterior("1.0.0", "1.0.1"))
    }

    @Test fun `una version mal escrita nunca es posterior`() {
        listOf("", "v2.0", "2.0-beta", "2..0", "99999999999.0", "-1").forEach {
            assertFalse(it, esPosterior(it, "1.0.0"))
        }
    }

    @Test fun `lee una publicacion completa`() {
        val p = leerPublicacion(json())
        assertEquals("1.2.0", p.version)
        assertEquals("Mejoras", p.notas)
        assertEquals("$descargas/lector-1.2.0.apk", p.urlApk)
        assertEquals("$descargas/lector-1.2.0.apk.sha256", p.urlSuma)
        assertEquals(5000, p.tamano)
        assertEquals("", leerPublicacion(json(notas = "null")).notas)
    }

    @Test fun `rechaza publicaciones que no siguen el convenio`() {
        val incompleta = R.string.actualizar_error_incompleta
        comprobarError(incompleta) { leerPublicacion(json(etiqueta = "1.2.0")) }
        comprobarError(incompleta) { leerPublicacion(json(etiqueta = "v1.2.0-beta")) }
        comprobarError(incompleta) { leerPublicacion(json(etiqueta = "v1.3.0")) }
        comprobarError(incompleta) { leerPublicacion(json(adjuntos = listOf(adjunto("lector-1.2.0.apk")))) }
        comprobarError(R.string.actualizar_error_respuesta) { leerPublicacion("<html>") }
        comprobarError(R.string.actualizar_error_respuesta) { leerPublicacion("{}") }
    }

    @Test fun `rechaza adjuntos enormes o de otro servidor`() {
        val suma = adjunto("lector-1.2.0.apk.sha256")
        comprobarError(R.string.actualizar_error_tamano) {
            leerPublicacion(json(adjuntos = listOf(adjunto("lector-1.2.0.apk", tamano = TAMANO_MAXIMO_APK + 1), suma)))
        }
        comprobarError(R.string.actualizar_error_direccion) {
            leerPublicacion(json(adjuntos = listOf(adjunto("lector-1.2.0.apk", "https://ejemplo.com/a.apk"), suma)))
        }
    }

    @Test fun `solo admite https en GitHub`() {
        validarUrl("https://api.github.com/repos/a/b/releases/latest")
        validarUrl("https://release-assets.githubusercontent.com/x?sig=a%2Bb&jwt=c.d")
        validarUrl("https://github.com:443/a")
        val usuario = "usuario"
        listOf(
            "http://github.com/a",
            "https://github.com.ejemplo.com/a",
            "https://ejemplo.com/github.com",
            "https://$usuario@ejemplo.com/a",
            "https://$usuario@github.com/a",
            "https://github.com:8443/a",
            "https://raw.githubusercontent.com/a",
            "file:///sdcard/a.apk",
            "/relativa",
            "no es una url",
        ).forEach { url -> comprobarError(R.string.actualizar_error_direccion) { validarUrl(url) } }
    }

    @Test fun `valida el destino de las redirecciones`() {
        val base = URI("https://github.com/a/b")
        assertEquals("https://github.com/c", validarUrl("/c", base).toString())
        comprobarError(R.string.actualizar_error_direccion) { validarUrl("http://github.com/c", base) }
        comprobarError(R.string.actualizar_error_direccion) { validarUrl("//ejemplo.com/c", base) }
    }

    @Test fun `lee la suma con o sin nombre`() {
        val apk = "lector-1.2.0.apk"
        assertEquals(hash, leerSuma(hash, apk))
        assertEquals(hash, leerSuma("${hash.uppercase()}  $apk\r\n", apk))
        assertEquals(hash, leerSuma("$hash *$apk\n", apk))
        listOf("", hash.dropLast(1), hash + "a", "$hash  otro.apk", "$hash  $apk\n$hash  $apk").forEach {
            comprobarError(R.string.actualizar_error_suma) { leerSuma(it, apk) }
        }
    }
}
