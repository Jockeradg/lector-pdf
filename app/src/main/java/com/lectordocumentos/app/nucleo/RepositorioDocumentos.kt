package com.lectordocumentos.app.nucleo

import android.net.Uri
import kotlinx.coroutines.flow.Flow

interface RepositorioDocumentos {
    /** Más reciente primero. */
    val recientes: Flow<List<Documento>>

    /** Copia el contenido a la app. Lanza [ErrorImportacion] con un mensaje para mostrar. */
    suspend fun importar(uri: Uri, mime: String? = null): Documento
    suspend fun obtener(id: String): Documento?
    suspend fun marcarAbierto(id: String)
    suspend fun guardarPagina(id: String, pagina: Int)
    suspend fun eliminar(id: String)
}

class ErrorImportacion(mensaje: String, causa: Throwable? = null) : Exception(mensaje, causa)
