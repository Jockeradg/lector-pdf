package com.lectordocumentos.app.nucleo

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

// La app está solo en español, aunque el teléfono use otro idioma.
private val ESPANOL: Locale = Locale.forLanguageTag("es-ES")
private val HORA = DateTimeFormatter.ofPattern("H:mm", ESPANOL)
private val DIA = DateTimeFormatter.ofPattern("d MMM", ESPANOL)
private val DIA_Y_ANO = DateTimeFormatter.ofPattern("d MMM yyyy", ESPANOL)

fun fechaRelativa(momento: Long, ahora: Long, zona: ZoneId = ZoneId.systemDefault()): String {
    val fecha = Instant.ofEpochMilli(momento).atZone(zona)
    // Un documento abierto después de tomar "ahora" se trata como recién abierto.
    val hoy = Instant.ofEpochMilli(maxOf(momento, ahora)).atZone(zona)
    val minutos = ChronoUnit.MINUTES.between(fecha, hoy)
    val dias = ChronoUnit.DAYS.between(fecha.toLocalDate(), hoy.toLocalDate())
    return when {
        minutos < 1 -> "Ahora mismo"
        minutos < 60 -> "Hace $minutos min"
        dias == 0L -> "Hoy, ${HORA.format(fecha)}"
        dias == 1L -> "Ayer, ${HORA.format(fecha)}"
        dias < 7 -> "Hace $dias días"
        fecha.year == hoy.year -> DIA.format(fecha)
        else -> DIA_Y_ANO.format(fecha)
    }
}

fun tamanoLegible(bytes: Long): String = when {
    bytes < 1_000 -> "$bytes B"
    bytes < 999_500 -> "%.0f kB".format(ESPANOL, bytes / 1e3)
    bytes < 999_500_000 -> "%.1f MB".format(ESPANOL, bytes / 1e6)
    else -> "%.1f GB".format(ESPANOL, bytes / 1e9)
}
