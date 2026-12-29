package com.lectordocumentos.app.inicio

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lectordocumentos.app.LectorApp
import com.lectordocumentos.app.nucleo.Documento
import com.lectordocumentos.app.nucleo.Miniaturas
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class InicioViewModel(app: Application) : AndroidViewModel(app) {
    private val repositorio = (app as LectorApp).repositorio
    val miniaturas = Miniaturas(Miniaturas.carpeta(app))

    /** Una apertura concreta: si el documento se vuelve a abrir, deja de estar oculto. */
    private data class Apertura(val id: String, val momento: Long)

    private val Documento.apertura get() = Apertura(id, abiertoEn)

    private val ocultos = MutableStateFlow(emptySet<Apertura>())

    /** null mientras se lee la lista. */
    val documentos: StateFlow<List<Documento>?> =
        combine(repositorio.recientes, ocultos) { lista, ocultos ->
            lista.filter { it.apertura !in ocultos }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _quitado = MutableStateFlow<Documento?>(null)

    /** Documento recién quitado, mientras se pueda deshacer. */
    val quitado: StateFlow<Documento?> = _quitado.asStateFlow()
    private var espera: Job? = null

    fun quitar(documento: Documento, plazoMs: Long) {
        confirmarQuitado()
        ocultos.update { it + documento.apertura }
        _quitado.value = documento
        espera = viewModelScope.launch {
            delay(plazoMs)
            confirmarQuitado()
        }
    }

    fun deshacer() {
        espera?.cancel()
        val documento = _quitado.value ?: return
        _quitado.value = null
        ocultos.update { it - documento.apertura }
    }

    private fun confirmarQuitado() {
        espera?.cancel()
        val documento = _quitado.value ?: return
        _quitado.value = null
        ambitoBorrado.launch {
            // Pudo abrirse otra vez desde Drive durante el plazo: entonces se conserva.
            val actual = repositorio.obtener(documento.id)
            if (actual == null || actual.abiertoEn == documento.abiertoEn) repositorio.eliminar(documento.id)
            ocultos.update { it - documento.apertura }
        }
    }

    fun marcarAbierto(documento: Documento) {
        viewModelScope.launch { repositorio.marcarAbierto(documento.id) }
    }

    override fun onCleared() = confirmarQuitado()

    private companion object {
        /** Sobrevive a la pantalla para terminar un borrado ya decidido. */
        val ambitoBorrado = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
