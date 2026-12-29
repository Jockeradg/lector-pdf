package com.lectordocumentos.app.actualizar

import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.lectordocumentos.app.BuildConfig
import com.lectordocumentos.app.R
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface Estado {
    data object Reposo : Estado
    data object Buscando : Estado
    data object AlDia : Estado
    data class Disponible(val publicacion: Publicacion) : Estado
    data class FaltaPermiso(val publicacion: Publicacion) : Estado
    data class Descargando(val version: String) : Estado
    data object Instalando : Estado
    data class Confirmar(val sesion: Int, val pantalla: Intent, val mostrada: Boolean = false) : Estado
    data class Fallo(@param:StringRes val mensaje: Int) : Estado
}

/** Vive con el proceso, así que girar el teléfono no interrumpe la descarga. Se usa desde el hilo principal. */
internal object Actualizador {
    private const val UN_DIA = 24L * 60 * 60 * 1000
    private const val ULTIMA_BUSQUEDA = "ultima_busqueda"
    private const val VERSION_VISTA = "version_vista"

    private val ambito = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var trabajo: Job? = null

    @Volatile
    private var sesionActual = -1

    private val _estado = MutableStateFlow<Estado>(Estado.Reposo)
    val estado = _estado.asStateFlow()

    private val _progreso = MutableStateFlow(0f)
    val progreso = _progreso.asStateFlow()

    private val _hayNueva = MutableStateFlow(false)
    val hayNueva = _hayNueva.asStateFlow()

    fun buscar(contexto: Context) {
        val app = contexto.applicationContext
        lanzar(Estado.Buscando) {
            val publicacion = consultar(app)
            _estado.value =
                if (esNueva(publicacion.version)) Estado.Disponible(publicacion) else Estado.AlDia
        }
    }

    /** Como mucho una consulta al día, y solo enciende el indicador. */
    fun buscarEnSilencio(contexto: Context) {
        val app = contexto.applicationContext
        val ajustes = ajustes(app)
        _hayNueva.value = ajustes.getString(VERSION_VISTA, null)?.let(::esNueva) == true
        if (trabajo?.isActive == true) return
        if (abs(System.currentTimeMillis() - ajustes.getLong(ULTIMA_BUSQUEDA, 0)) < UN_DIA) return
        ambito.launch {
            try {
                consultar(app)
            } catch (_: ErrorActualizar) {
                // Sin conexión o sin publicaciones: se volverá a mirar otro día.
            }
        }
    }

    fun actualizar(contexto: Context, publicacion: Publicacion) {
        val app = contexto.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) {
            _estado.value = Estado.FaltaPermiso(publicacion)
            return
        }
        _progreso.value = 0f
        lanzar(Estado.Descargando(publicacion.version)) { descargarEInstalar(app, publicacion) }
    }

    /** Al volver de los ajustes, continúa si ya se dio el permiso. */
    fun alVolver(contexto: Context) {
        val actual = _estado.value
        if (actual is Estado.FaltaPermiso && contexto.packageManager.canRequestPackageInstalls()) {
            actualizar(contexto, actual.publicacion)
        }
    }

    fun cerrar() {
        trabajo?.cancel()
        sesionActual = -1
        _estado.value = Estado.Reposo
    }

    fun pedirConfirmacion(sesion: Int, pantalla: Intent) {
        if (sesion == sesionActual) _estado.value = Estado.Confirmar(sesion, pantalla)
    }

    fun confirmacionMostrada(confirmar: Estado.Confirmar) {
        _estado.value = confirmar.copy(mostrada = true)
    }

    fun terminar(sesion: Int, @StringRes error: Int?) {
        if (sesion == sesionActual) _estado.value = error?.let(Estado::Fallo) ?: Estado.Reposo
    }

    private suspend fun consultar(app: Context): Publicacion {
        val ajustes = ajustes(app)
        ajustes.edit { putLong(ULTIMA_BUSQUEDA, System.currentTimeMillis()) }
        val publicacion = ClienteGitHub.ultimaPublicacion(BuildConfig.REPO_GITHUB)
        ajustes.edit { putString(VERSION_VISTA, publicacion.version) }
        _hayNueva.value = esNueva(publicacion.version)
        return publicacion
    }

    private suspend fun descargarEInstalar(app: Context, publicacion: Publicacion) {
        val apk = withContext(Dispatchers.IO) { archivoNuevo(app) }
        try {
            val esperada = ClienteGitHub.suma(publicacion)
            val obtenida = ClienteGitHub.descargarApk(publicacion, apk) { _progreso.value = it }
            if (obtenida != esperada) throw ErrorActualizar(R.string.actualizar_error_suma)
            withContext(Dispatchers.IO) { Instalador.comprobar(app, apk) }
            _estado.value = Estado.Instalando
            withContext(Dispatchers.IO) { Instalador.instalar(app, apk) { sesionActual = it } }
        } finally {
            // El sistema ya tiene su propia copia.
            apk.delete()
        }
    }

    /** Vacía la carpeta por si quedó una descarga a medias y reserva un archivo. */
    private fun archivoNuevo(app: Context): File = try {
        val carpeta = File(app.cacheDir, "actualizaciones")
        carpeta.deleteRecursively()
        carpeta.mkdirs()
        File.createTempFile("lector-", ".apk", carpeta)
    } catch (e: IOException) {
        throw ErrorActualizar(R.string.actualizar_error_espacio, e)
    }

    private fun lanzar(inicial: Estado, tarea: suspend () -> Unit) {
        trabajo?.cancel()
        _estado.value = inicial
        trabajo = ambito.launch {
            try {
                tarea()
            } catch (e: ErrorActualizar) {
                ensureActive()
                _estado.value = Estado.Fallo(e.mensaje)
            }
        }
    }

    private fun esNueva(version: String) = esPosterior(version, BuildConfig.VERSION_NAME)

    private fun ajustes(app: Context) = app.getSharedPreferences("actualizar", Context.MODE_PRIVATE)
}
