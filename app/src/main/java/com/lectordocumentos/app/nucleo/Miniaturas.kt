package com.lectordocumentos.app.nucleo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** Primera página de cada documento, en memoria y en la caché del disco. */
class Miniaturas(private val carpeta: File) {
    private val memoria = LruCache<String, Bitmap>(60)
    private val hilo = Dispatchers.IO.limitedParallelism(1)

    fun enMemoria(documento: Documento): Bitmap? = memoria[documento.id]

    /** null si no se puede dibujar (con contraseña, dañado...). */
    suspend fun obtener(documento: Documento): Bitmap? {
        enMemoria(documento)?.let { return it }
        val archivo = archivoMiniatura(carpeta, documento.id)
        val guardada = withContext(hilo) { archivo.exists() }
        // Dibujar espera a que la pantalla lleve un momento quieta: recién importado un documento
        // se está abriendo el lector, que tiene prioridad, y esta llamada se cancelará.
        if (!guardada) delay(ESPERA_MS)
        return withContext(hilo) {
            try {
                if (guardada) BitmapFactory.decodeFile(archivo.path) else crear(documento, archivo)
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }?.also { memoria.put(documento.id, it) }
    }

    private fun crear(documento: Documento, destino: File): Bitmap {
        carpeta.mkdirs()
        // El archivo vacío significa "sin miniatura". Se crea antes de dibujar para que un PDF
        // que tumbe el motor nativo no vuelva a cerrar la app cada vez que se abra.
        destino.createNewFile()
        val imagen = dibujar(documento.archivo)
        destino.outputStream().use { imagen.compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, it) }
        return imagen
    }

    private fun dibujar(pdf: File): Bitmap {
        val imagen = Bitmap.createBitmap(ANCHO, ALTO, Bitmap.Config.ARGB_8888)
        imagen.eraseColor(Color.WHITE)
        ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { documento ->
                documento.openPage(0).use { pagina ->
                    // Cubre todo el hueco, centrado a lo ancho y alineado arriba.
                    val escala = maxOf(ANCHO / pagina.width.toFloat(), ALTO / pagina.height.toFloat())
                    val matriz = Matrix().apply {
                        setScale(escala, escala)
                        postTranslate((ANCHO - pagina.width * escala) / 2, 0f)
                    }
                    pagina.render(imagen, null, matriz, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
        return imagen
    }

    companion object {
        private const val ESPERA_MS = 500L

        // 52 x 68 dp a la densidad del Pixel 8 (420 ppp).
        private const val ANCHO = 137
        private const val ALTO = 179

        fun carpeta(contexto: Context) = File(contexto.cacheDir, "miniaturas")
    }
}
