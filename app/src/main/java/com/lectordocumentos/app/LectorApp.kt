package com.lectordocumentos.app

import android.app.Application
import com.lectordocumentos.app.nucleo.RepositorioDocumentos
import com.lectordocumentos.app.nucleo.RepositorioLocal

class LectorApp : Application() {
    val repositorio: RepositorioDocumentos by lazy { RepositorioLocal(this) }
}
