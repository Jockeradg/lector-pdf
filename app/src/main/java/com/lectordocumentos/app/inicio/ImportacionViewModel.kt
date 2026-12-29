package com.lectordocumentos.app.inicio

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lectordocumentos.app.LectorApp
import com.lectordocumentos.app.nucleo.Documento
import com.lectordocumentos.app.nucleo.ErrorImportacion
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface EstadoImportacion {
    data object Inactivo : EstadoImportacion
    data object Abriendo : EstadoImportacion
    data class Listo(val documento: Documento) : EstadoImportacion
    data class Fallo(val mensaje: String, val sePuedeReintentar: Boolean) : EstadoImportacion
}

/** Vive en un ViewModel para que girar el teléfono no repita ni corte la copia. */
class ImportacionViewModel(app: Application) : AndroidViewModel(app) {
    private val repositorio = (app as LectorApp).repositorio
    private val _estado = MutableStateFlow<EstadoImportacion>(EstadoImportacion.Inactivo)
    val estado: StateFlow<EstadoImportacion> = _estado.asStateFlow()

    private var tarea: Job? = null
    private var uriActual: Uri? = null

    fun importar(uri: Uri) {
        tarea?.cancel()
        uriActual = uri
        _estado.value = EstadoImportacion.Abriendo
        tarea = viewModelScope.launch {
            _estado.value = try {
                EstadoImportacion.Listo(repositorio.importar(uri))
            } catch (e: ErrorImportacion) {
                EstadoImportacion.Fallo(e.message.orEmpty(), sePuedeReintentar = true)
            }
        }
    }

    fun fallar(mensaje: String) {
        terminar()
        _estado.value = EstadoImportacion.Fallo(mensaje, sePuedeReintentar = false)
    }

    fun reintentar() {
        uriActual?.let(::importar)
    }

    /** Cancela lo que hubiera en curso y olvida el resultado. */
    fun terminar() {
        tarea?.cancel()
        uriActual = null
        _estado.value = EstadoImportacion.Inactivo
    }
}
