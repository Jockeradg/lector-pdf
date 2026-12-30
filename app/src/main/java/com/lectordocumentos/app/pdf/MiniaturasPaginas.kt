package com.lectordocumentos.app.pdf

import android.graphics.Bitmap
import android.util.LruCache
import android.util.Size
import androidx.pdf.PdfDocument
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Páginas en pequeño para la vista en bloque. Las dibuja el motor aislado que ya tiene abierto el
 * documento, así que también valen con contraseña, y no se guardan en el disco.
 *
 * [enUso] dice si el visor tiene abierta una página: entonces la cierra él.
 */
class MiniaturasPaginas(private val documento: PdfDocument, private val enUso: (Int) -> Boolean) {

    private val memoria = object : LruCache<Int, Bitmap>(MEMORIA_BYTES) {
        override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount
    }

    /** De una en una: el motor no dibuja en paralelo y así las que ya no se ven se descartan. */
    private val turno = Mutex()

    /** No se reintentan: una página puede tumbar el motor. */
    private val fallidas = mutableSetOf<Int>()

    fun enMemoria(pagina: Int): Bitmap? = memoria[pagina]

    /** null si la página no se puede dibujar. */
    suspend fun obtener(pagina: Int): Bitmap? {
        enMemoria(pagina)?.let { return it }
        // Las que solo pasan de largo al desplazarse deprisa se cancelan aquí.
        delay(ESPERA_MS)
        return turno.withLock {
            // Una vez pedida se termina: cerrar una página a medio dibujar haría fallar al motor.
            withContext(NonCancellable) {
                enMemoria(pagina) ?: if (pagina in fallidas) null else dibujar(pagina)
            }
        }
    }

    private suspend fun dibujar(pagina: Int): Bitmap? {
        repeat(INTENTOS) {
            try {
                val medidas = documento.getPageInfo(pagina)
                val fuente = documento.getPageBitmapSource(pagina)
                try {
                    return fuente.getBitmap(encajar(medidas.width, medidas.height)).also { memoria.put(pagina, it) }
                } finally {
                    if (!enUso(pagina)) fuente.close()
                }
            } catch (_: IllegalStateException) {
                // El cierre anterior de esta misma página ha coincidido con la petición.
                delay(ESPERA_MS)
            } catch (_: Exception) {
                fallidas += pagina
                return null
            }
        }
        fallidas += pagina
        return null
    }

    companion object {
        // Una celda de tres columnas a la densidad del Pixel 8 (420 ppp).
        private const val ANCHO = 320
        private const val ALTO = 452
        private const val MEMORIA_BYTES = 64 * 1024 * 1024
        private const val ESPERA_MS = 60L
        private const val INTENTOS = 3

        /** Tamaño de la imagen de una página, entera y sin deformar, dentro de una celda. */
        internal fun medidasMiniatura(ancho: Int, alto: Int): Pair<Int, Int> {
            if (ancho <= 0 || alto <= 0) return ANCHO to ALTO
            val escala = min(ANCHO / ancho.toFloat(), ALTO / alto.toFloat())
            return (ancho * escala).roundToInt().coerceAtLeast(1) to (alto * escala).roundToInt().coerceAtLeast(1)
        }

        private fun encajar(ancho: Int, alto: Int) = medidasMiniatura(ancho, alto).let { (w, h) -> Size(w, h) }
    }
}