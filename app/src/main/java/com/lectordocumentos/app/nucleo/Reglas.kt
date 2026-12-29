package com.lectordocumentos.app.nucleo

import kotlinx.coroutines.delay
import java.io.IOException

private const val NOMBRE_MAXIMO = 150
const val NOMBRE_POR_DEFECTO = "Documento.pdf"

/** La cabecera puede ir precedida de basura, pero siempre dentro de los primeros 1024 bytes. */
const val BYTES_CABECERA = 1024

private val CABECERA = "%PDF-".toByteArray(Charsets.US_ASCII)
private val FINAL = "%%EOF".toByteArray(Charsets.US_ASCII)

fun tieneCabeceraPdf(datos: ByteArray, longitud: Int = datos.size): Boolean =
    contiene(datos, minOf(longitud, BYTES_CABECERA), CABECERA)

fun tieneFinalPdf(cola: ByteArray): Boolean = contiene(cola, cola.size, FINAL)

private fun contiene(datos: ByteArray, longitud: Int, buscado: ByteArray): Boolean =
    (0..longitud - buscado.size).any { i -> buscado.indices.all { datos[i + it] == buscado[it] } }

/**
 * El nombre lo elige otra app y solo sirve para mostrarlo. Se quitan rutas, saltos de línea y
 * caracteres invisibles o de dirección de texto que permitirían disfrazarlo.
 */
fun limpiarNombre(original: String?): String? {
    val limpio = original.orEmpty()
        .substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\s]+"), " ")
        .trim()
    if (limpio.all { it == '.' || it == ' ' }) return null
    if (limpio.length <= NOMBRE_MAXIMO) return limpio
    val extension = if (limpio.endsWith(".pdf", ignoreCase = true)) limpio.takeLast(4) else ""
    // No partir un emoji (par sustituto) por la mitad.
    val corte = limpio.take(NOMBRE_MAXIMO - extension.length - 1).dropLastWhile { it.isHighSurrogate() }
    return corte.trimEnd() + "…" + extension
}

/** Solo contenido de otras apps: aceptar el nuestro permitiría sacar copias privadas. */
fun esOrigenPermitido(esquema: String?, autoridad: String?, paquete: String): Boolean {
    if (esquema != "content" || autoridad.isNullOrBlank()) return false
    // Android admite "usuario@autoridad" en las uris de contenido.
    val sinUsuario = autoridad.substringAfterLast('@').lowercase()
    val propio = paquete.lowercase()
    return sinUsuario != propio && !sinUsuario.startsWith("$propio.")
}

/**
 * Repite [intento] tras cada espera si falla la lectura. Recibe la huella de la copia dudosa
 * anterior, si la hubo.
 */
suspend fun <T> conReintentos(esperasMs: List<Long>, intento: suspend (huella: String?) -> T): T {
    var huella: String? = null
    for (espera in esperasMs) {
        try {
            return intento(huella)
        } catch (e: IOException) {
            huella = (e as? CopiaIncompleta)?.huella
        }
        delay(espera)
    }
    return intento(huella)
}

/** La copia parece cortada. [huella] identifica lo recibido, para compararlo con otro intento. */
class CopiaIncompleta(val huella: String?) : IOException("Copia incompleta")
