package com.lectordocumentos.app.actualizar

import androidx.annotation.StringRes
import com.lectordocumentos.app.R
import java.net.URI
import java.net.URISyntaxException
import org.json.JSONException
import org.json.JSONObject

/** Fallo que se enseña al usuario con el texto [mensaje]. */
internal class ErrorActualizar(@param:StringRes val mensaje: Int, causa: Throwable? = null) : Exception(causa)

/** Versión publicada en GitHub con su APK y su suma SHA-256. */
internal data class Publicacion(
    val version: String,
    val notas: String,
    val urlApk: String,
    val urlSuma: String,
    val tamano: Long,
) {
    val nombreApk get() = nombreApk(version)
}

internal const val TAMANO_MAXIMO_APK = 150L * 1024 * 1024

private val FORMATO_VERSION = Regex("""\d{1,9}(\.\d{1,9}){0,3}""")
private val FORMATO_SUMA = Regex("""([0-9a-fA-F]{64})(?:\s+\*?(\S+))?""")
private val SERVIDORES = setOf(
    "api.github.com",
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
)

private fun nombreApk(version: String) = "lector-$version.apk"

/** Compara número a número: 1.10 es mayor que 1.9, y 1.0 equivale a 1.0.0. */
internal fun esPosterior(candidata: String, actual: String): Boolean {
    val a = partes(candidata) ?: return false
    val b = partes(actual) ?: return false
    for (i in 0 until maxOf(a.size, b.size)) {
        val diferencia = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
        if (diferencia != 0) return diferencia > 0
    }
    return false
}

private fun partes(version: String): List<Int>? =
    if (FORMATO_VERSION.matches(version)) version.split('.').map(String::toInt) else null

/** Interpreta la respuesta de `releases/latest`. */
internal fun leerPublicacion(json: String): Publicacion {
    try {
        val raiz = JSONObject(json)
        val etiqueta = raiz.getString("tag_name")
        val version = etiqueta.removePrefix("v")
        if (!etiqueta.startsWith("v") || !FORMATO_VERSION.matches(version)) throw incompleta()

        val adjuntos = raiz.getJSONArray("assets").let { lista ->
            (0 until lista.length()).map(lista::getJSONObject).associateBy { it.getString("name") }
        }
        val apk = adjuntos[nombreApk(version)] ?: throw incompleta()
        val suma = adjuntos["${nombreApk(version)}.sha256"] ?: throw incompleta()
        val tamano = apk.getLong("size")
        if (tamano !in 1..TAMANO_MAXIMO_APK) throw ErrorActualizar(R.string.actualizar_error_tamano)
        return Publicacion(
            version = version,
            notas = if (raiz.isNull("body")) "" else raiz.getString("body").trim(),
            urlApk = validarUrl(apk.getString("browser_download_url")).toString(),
            urlSuma = validarUrl(suma.getString("browser_download_url")).toString(),
            tamano = tamano,
        )
    } catch (e: JSONException) {
        throw ErrorActualizar(R.string.actualizar_error_respuesta, e)
    }
}

private fun incompleta() = ErrorActualizar(R.string.actualizar_error_incompleta)

/** Solo HTTPS y servidores de GitHub. [base] resuelve las redirecciones relativas. */
internal fun validarUrl(url: String, base: URI? = null): URI {
    val uri = try {
        URI(url).let { base?.resolve(it) ?: it }
    } catch (e: URISyntaxException) {
        throw ErrorActualizar(R.string.actualizar_error_direccion, e)
    }
    val permitida = uri.scheme.equals("https", ignoreCase = true) &&
        uri.host?.lowercase() in SERVIDORES &&
        uri.rawUserInfo == null &&
        uri.port in setOf(-1, 443)
    if (!permitida) throw ErrorActualizar(R.string.actualizar_error_direccion)
    return uri
}

/** Acepta el hash solo o la línea de `sha256sum`; si lleva nombre, debe ser el del APK. */
internal fun leerSuma(texto: String, nombreApk: String): String {
    val partes = FORMATO_SUMA.matchEntire(texto.trim())?.groupValues
    if (partes == null || (partes[2].isNotEmpty() && partes[2] != nombreApk)) {
        throw ErrorActualizar(R.string.actualizar_error_suma)
    }
    return partes[1].lowercase()
}
