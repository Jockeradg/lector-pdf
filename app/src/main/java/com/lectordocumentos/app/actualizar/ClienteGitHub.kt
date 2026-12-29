package com.lectordocumentos.app.actualizar

import com.lectordocumentos.app.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal object ClienteGitHub {
    private const val MAX_REDIRECCIONES = 5
    private const val MAX_RESPUESTA = 1024L * 1024
    private const val MAX_SUMA = 1024L

    suspend fun ultimaPublicacion(repo: String): Publicacion =
        leerPublicacion(texto("https://api.github.com/repos/$repo/releases/latest", MAX_RESPUESTA))

    suspend fun suma(publicacion: Publicacion): String =
        leerSuma(texto(publicacion.urlSuma, MAX_SUMA), publicacion.nombreApk)

    /** Descarga el APK en [destino] y devuelve su SHA-256. */
    suspend fun descargarApk(publicacion: Publicacion, destino: File, progreso: (Float) -> Unit): String {
        val resumen = MessageDigest.getInstance("SHA-256")
        destino.outputStream().use { salida ->
            descargar(publicacion.urlApk, publicacion.tamano, salida) { bloque, cantidad, total ->
                resumen.update(bloque, 0, cantidad)
                progreso(total.toFloat() / publicacion.tamano)
            }
        }
        return resumen.digest().joinToString("") { "%02x".format(it) }
    }

    private suspend fun texto(url: String, maximo: Long): String =
        ByteArrayOutputStream().also { descargar(url, maximo, it) }.toString("UTF-8")

    private suspend fun descargar(
        url: String,
        maximo: Long,
        salida: OutputStream,
        alLeer: (bloque: ByteArray, cantidad: Int, total: Long) -> Unit = { _, _, _ -> },
    ) = withContext(Dispatchers.IO) {
        try {
            val conexion = conectar(url)
            try {
                if (conexion.contentLengthLong > maximo) throw ErrorActualizar(R.string.actualizar_error_tamano)
                val bloque = ByteArray(64 * 1024)
                var total = 0L
                conexion.inputStream.use { entrada ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val cantidad = entrada.read(bloque)
                        if (cantidad < 0) break
                        total += cantidad
                        if (total > maximo) throw ErrorActualizar(R.string.actualizar_error_tamano)
                        salida.write(bloque, 0, cantidad)
                        alLeer(bloque, cantidad, total)
                    }
                }
            } finally {
                conexion.disconnect()
            }
        } catch (e: IOException) {
            throw ErrorActualizar(R.string.actualizar_error_red, e)
        }
    }

    /** Sigue las redirecciones a mano para validar cada destino. */
    private fun conectar(url: String): HttpsURLConnection {
        var uri = validarUrl(url)
        repeat(MAX_REDIRECCIONES) {
            val conexion = uri.toURL().openConnection() as HttpsURLConnection
            conexion.instanceFollowRedirects = false
            conexion.connectTimeout = 15_000
            conexion.readTimeout = 15_000
            // El agente por defecto de Android delata el modelo y la versión del teléfono.
            conexion.setRequestProperty("User-Agent", "android-app")
            conexion.setRequestProperty("Accept-Encoding", "identity")
            when (val codigo = conexion.responseCode) {
                200 -> return conexion
                301, 302, 303, 307, 308 -> {
                    val destino = conexion.getHeaderField("Location")
                    conexion.disconnect()
                    uri = validarUrl(destino ?: throw ErrorActualizar(R.string.actualizar_error_respuesta), uri)
                }
                else -> {
                    conexion.disconnect()
                    throw ErrorActualizar(
                        when (codigo) {
                            404 -> R.string.actualizar_error_no_encontrada
                            403, 429 -> R.string.actualizar_error_limite
                            else -> R.string.actualizar_error_respuesta
                        },
                    )
                }
            }
        }
        throw ErrorActualizar(R.string.actualizar_error_respuesta)
    }
}
