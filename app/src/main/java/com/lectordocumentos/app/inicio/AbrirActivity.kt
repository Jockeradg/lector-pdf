package com.lectordocumentos.app.inicio

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.lectordocumentos.app.R
import com.lectordocumentos.app.nucleo.Navegacion
import com.lectordocumentos.app.tema.TemaLector
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Recibe un PDF de otra app, lo copia y abre el lector en esta misma tarea; al volver atrás se
 * regresa a la app de origen.
 */
class AbrirActivity : ComponentActivity() {
    private val importacion: ImportacionViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val desdeRecientes = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && desdeRecientes) {
            // El permiso sobre el archivo ya caducó, pero el documento sigue en la lista.
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        // Tras girar, el ViewModel ya está en marcha; tras cerrarse el proceso, hay que empezar.
        if (importacion.estado.value == EstadoImportacion.Inactivo) procesar(intent)

        setContent {
            TemaLector {
                val estado by importacion.estado.collectAsStateWithLifecycle()
                PantallaAbrir(estado, alReintentar = importacion::reintentar, alCerrar = ::finish)
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val listo = importacion.estado.filterIsInstance<EstadoImportacion.Listo>().first()
                if (!isFinishing) {
                    startActivity(Navegacion.intentLector(this@AbrirActivity, listo.documento))
                    finish()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        procesar(intent)
    }

    private fun procesar(intent: Intent) {
        val uri = uriDe(intent)
        if (uri != null) importacion.importar(uri) else importacion.fallar(getString(R.string.inicio_error_sin_archivo))
    }

    private fun uriDe(intent: Intent): Uri? = try {
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            else -> null
        }
    } catch (_: RuntimeException) {
        null // Extras malformados por la otra app.
    }
}
