package com.lectordocumentos.app.nucleo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import android.util.LruCache
import android.util.Size
import androidx.pdf.SandboxedPdfLoader
import java.io.File
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Primera página de cada documento, en memoria y en la caché del disco. El PDF se lee siempre en el
 * proceso aislado de la biblioteca: uno malicioso no debe llegar a tocar el de la app.
 */
class Miniaturas(contexto: Context) {
    private val carpeta = carpeta(contexto)
    private val lector = SandboxedPdfLoader(contexto.applicationContext, Dispatchers.IO)
    private val memoria = LruCache<String, Bitmap>(60)
    private val turno = Mutex()

    fun enMemoria(documento: Documento): Bitmap? = memoria[documento.id]

    /** null si no se puede dibujar (con contraseña, dañado...). */
    suspend fun obtener(documento: Documento): Bitmap? {
        enMemoria(documento)?.let { return it }
        val archivo = archivoMiniatura(carpeta, documento.id)
        val guardada = withContext(Dispatchers.IO) { archivo.exists() }
        // Dibujar espera a que la pantalla lleve un momento quieta: recién importado un documento
        // se está abriendo el lector, que tiene prioridad, y esta llamada se cancelará.
        if (!guardada) delay(ESPERA_MS)
        return turno.withLock {
            // Una vez empezada se termina: a medias quedaría marcada como imposible de dibujar.
            withContext(Dispatchers.IO + NonCancellable) {
                try {
                    if (archivo.exists()) BitmapFactory.decodeFile(archivo.path) else crear(documento, archivo)
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
            }
        }?.also { memoria.put(documento.id, it) }
    }

    private suspend fun crear(documento: Documento, destino: File): Bitmap {
        carpeta.mkdirs()
        // El archivo vacío significa "sin miniatura". Se crea antes de dibujar para no insistir
        // con un PDF que tumba el motor.
        destino.createNewFile()
        // Si el motor cae, la biblioteca lo arranca de nuevo y reintenta; el límite evita que un solo
        // documento haga esperar a los demás.
        val imagen = withTimeout(LIMITE_MS) { dibujar(documento.archivo) }
        destino.outputStream().use { imagen.compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, it) }
        return imagen
    }

    private suspend fun dibujar(pdf: File): Bitmap =
        lector.openDocument(Uri.fromFile(pdf), null).use { documento ->
            val pagina = documento.getPageInfo(0)
            // Cubre todo el hueco, centrado a lo ancho y alineado arriba.
            val escala = maxOf(ANCHO / pagina.width.toFloat(), ALTO / pagina.height.toFloat())
            val ancho = ceil(pagina.width * escala).toInt()
            val alto = ceil(pagina.height * escala).toInt()
            val izquierda = (ancho - ANCHO) / 2
            documento.getPageBitmapSource(0).use {
                it.getBitmap(Size(ancho, alto), Rect(izquierda, 0, izquierda + ANCHO, ALTO))
            }
        }

    companion object {
        private const val ESPERA_MS = 500L
        private const val LIMITE_MS = 15_000L

        // 52 x 68 dp a la densidad del Pixel 8 (420 ppp).
        private const val ANCHO = 137
        private const val ALTO = 179

        fun carpeta(contexto: Context) = File(contexto.cacheDir, "miniaturas")
    }
}
