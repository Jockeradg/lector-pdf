package com.lectordocumentos.app.pdf

import java.net.IDN

/** Dirección de un enlace del documento, ya comprobada y lista para enseñarla tal como es. */
data class EnlaceExterno(
    val direccion: String,
    /** Posición del sitio web dentro de [direccion]; vacía en correos y teléfonos. */
    val sitio: IntRange = IntRange.EMPTY,
    val sinCifrar: Boolean = false,
    /** El nombre del sitio usa caracteres que pueden imitar a otro. */
    val enganoso: Boolean = false,
)

/** Devuelve nulo si el enlace no es web, correo o teléfono, o si está escrito para confundir. */
fun analizarEnlace(original: String): EnlaceExterno? {
    val texto = original.trim()
    // La barra invertida y los caracteres invisibles hacen que se lea un sitio y se abra otro.
    if (texto.any { it == '\\' || it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT }) return null

    val esquema = texto.substringBefore(':', "").lowercase()
    if (esquema == "mailto" || esquema == "tel") return EnlaceExterno(texto)
    if (esquema != "http" && esquema != "https") return null
    if (!texto.startsWith("//", esquema.length + 1)) return null

    val inicio = esquema.length + 3
    val fin = texto.indexOfAny(charArrayOf('/', '?', '#'), inicio).takeIf { it >= 0 } ?: texto.length
    // Lo que va antes de la arroba es un usuario, no el sitio: https://banco.es@example.com
    val inicioSitio = inicio + texto.substring(inicio, fin).lastIndexOf('@') + 1
    val sitio = texto.substring(inicioSitio, fin).replace(Regex(":\\d*$"), "")
    if (sitio.isEmpty() || '%' in sitio) return null
    val ascii = if (sitio.startsWith('[')) sitio else runCatching { IDN.toASCII(sitio) }.getOrNull() ?: return null

    return EnlaceExterno(
        direccion = texto.replaceRange(inicioSitio, inicioSitio + sitio.length, ascii),
        sitio = inicioSitio until inicioSitio + ascii.length,
        sinCifrar = esquema == "http",
        enganoso = ascii.lowercase().split('.').any { it.startsWith("xn--") },
    )
}
