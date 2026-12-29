package com.lectordocumentos.app.nucleo

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

class RepositorioLocal(contexto: Context) : RepositorioDocumentos {
    private val paquete = contexto.packageName
    private val resolver: ContentResolver = contexto.contentResolver
    private val almacen = AlmacenDocumentos(
        carpeta = File(contexto.filesDir, "documentos"),
        carpetaMiniaturas = Miniaturas.carpeta(contexto),
    )

    override val recientes = almacen.recientes
    override suspend fun obtener(id: String) = almacen.obtener(id)
    override suspend fun marcarAbierto(id: String) = almacen.marcarAbierto(id)
    override suspend fun guardarPagina(id: String, pagina: Int) = almacen.guardarPagina(id, pagina)
    override suspend fun eliminar(id: String) = almacen.eliminar(id)

    /** [mime] no se usa: Drive y WhatsApp suelen enviar uno genérico, así que manda el contenido. */
    override suspend fun importar(uri: Uri, mime: String?): Documento = withContext(Dispatchers.IO) {
        if (!esOrigenPermitido(uri.scheme, uri.authority, paquete)) {
            throw ErrorImportacion("No se puede abrir este tipo de enlace. Prueba a abrir el PDF desde la app Archivos.")
        }
        try {
            conReintentos(ESPERAS_MS) { huella -> copiar(uri, huella) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ErrorImportacion) {
            throw e
        } catch (e: Exception) {
            // Al cancelar se cierra la entrada, y eso llega aquí disfrazado de error de lectura.
            ensureActive()
            throw ErrorImportacion(mensajeDe(e), e)
        }
    }

    private suspend fun copiar(uri: Uri, huellaDudosa: String?): Documento = coroutineScope {
        val senal = CancellationSignal()
        val abierto = AtomicReference<Closeable?>()
        // Drive puede dejar bloqueada la apertura o la lectura; cancelar la señal y cerrar la suelta.
        val vigilante = launch(Dispatchers.Default) {
            try {
                awaitCancellation()
            } finally {
                senal.cancel()
                runCatching { abierto.get()?.close() }
            }
        }
        try {
            val datos = consultar(uri, senal)
            val descriptor = resolver.openAssetFileDescriptor(uri, "r", senal)
                ?: throw FileNotFoundException("El proveedor no ha devuelto el archivo")
            descriptor.use {
                it.createInputStream().use { entrada ->
                    abierto.set(entrada)
                    almacen.importar(
                        entrada = entrada,
                        nombre = datos.nombre ?: uri.lastPathSegment,
                        tamanoDeclarado = maxOf(datos.tamano, it.length),
                        huellaDudosa = huellaDudosa,
                    )
                }
            }
        } finally {
            vigilante.cancel()
        }
    }

    private class Datos(val nombre: String?, val tamano: Long)

    /** El nombre y el tamaño son opcionales: si el proveedor falla aquí, aún puede dar el archivo. */
    private fun consultar(uri: Uri, senal: CancellationSignal): Datos = try {
        val columnas = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        resolver.query(uri, columnas, null, null, null, senal)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val nombre = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val tamano = c.getColumnIndex(OpenableColumns.SIZE)
            Datos(
                nombre = if (nombre >= 0) limpiarNombre(c.getString(nombre)) else null,
                tamano = if (tamano >= 0 && !c.isNull(tamano)) c.getLong(tamano) else -1,
            )
        }
    } catch (_: RuntimeException) {
        null
    } ?: Datos(null, -1)

    private fun mensajeDe(error: Exception): String = when (error) {
        is SecurityException ->
            "La app de origen ya no permite leer este archivo. Vuelve a abrirlo desde allí."
        is FileNotFoundException ->
            "No se encuentra el archivo. Si está en Drive, comprueba la conexión a internet e inténtalo de nuevo."
        is CopiaIncompleta ->
            if (error.huella == null) "El archivo está vacío o no se ha podido descargar. Inténtalo de nuevo."
            else "El documento ha llegado incompleto. Comprueba la conexión a internet e inténtalo de nuevo."
        is IOException ->
            "La descarga se ha interrumpido. Comprueba la conexión a internet e inténtalo de nuevo."
        else ->
            "La app de origen no ha podido entregar el archivo. Inténtalo de nuevo o descárgalo antes en el teléfono."
    }

    private companion object {
        val ESPERAS_MS = listOf(400L, 1_500L)
    }
}
