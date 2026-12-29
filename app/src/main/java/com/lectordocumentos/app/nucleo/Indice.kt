package com.lectordocumentos.app.nucleo

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File

private val ID_VALIDO = Regex("[0-9a-f]{64}")

fun esIdValido(id: String): Boolean = ID_VALIDO.matches(id)

/** Convierte la lista de documentos a JSON y viceversa. */
object Indice {
    fun escribir(documentos: List<Documento>): String {
        val lista = JSONArray()
        documentos.forEach {
            lista.put(
                JSONObject()
                    .put("id", it.id)
                    .put("nombre", it.nombre)
                    .put("tamano", it.tamano)
                    .put("abiertoEn", it.abiertoEn)
                    .put("pagina", it.pagina),
            )
        }
        return JSONObject().put("version", 1).put("documentos", lista).toString()
    }

    /** Ignora lo que no entienda: un índice dañado nunca debe impedir abrir la app. */
    fun leer(texto: String, archivoDe: (String) -> File): List<Documento> {
        val lista = try {
            JSONObject(texto).optJSONArray("documentos")
        } catch (_: JSONException) {
            null
        } ?: return emptyList()
        return (0 until lista.length()).mapNotNull { i ->
            val entrada = lista.optJSONObject(i) ?: return@mapNotNull null
            val id = entrada.optString("id")
            if (!esIdValido(id)) return@mapNotNull null
            Documento(
                id = id,
                nombre = limpiarNombre(entrada.optString("nombre")) ?: NOMBRE_POR_DEFECTO,
                archivo = archivoDe(id),
                tamano = entrada.optLong("tamano"),
                abiertoEn = entrada.optLong("abiertoEn"),
                pagina = entrada.optInt("pagina").coerceAtLeast(0),
            )
        }.distinctBy { it.id }
    }
}
