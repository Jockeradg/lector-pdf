package com.lectordocumentos.app.nucleo

import java.io.File

/** PDF ya copiado al almacenamiento privado de la app. */
data class Documento(
    val id: String,
    val nombre: String,
    val archivo: File,
    val tamano: Long,
    /** Última apertura, en milisegundos. */
    val abiertoEn: Long,
    /** Última página visible, contando desde 0. */
    val pagina: Int = 0,
)
