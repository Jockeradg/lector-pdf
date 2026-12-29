package com.lectordocumentos.app.inicio

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.lectordocumentos.app.actualizar.AccionActualizar
import com.lectordocumentos.app.nucleo.Navegacion
import com.lectordocumentos.app.tema.TemaLector

class MainActivity : ComponentActivity() {
    private val inicio: InicioViewModel by viewModels()
    private val importacion: ImportacionViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TemaLector {
                PantallaInicio(
                    inicio = inicio,
                    importacion = importacion,
                    alAbrir = { startActivity(Navegacion.intentLector(this, it)) },
                    accionesExtra = { AccionActualizar() },
                )
            }
        }
    }
}
