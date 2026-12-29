package com.lectordocumentos.app.nucleo

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.lectordocumentos.app.LectorApp
import com.lectordocumentos.app.pdf.PdfActivity

object Navegacion {
    const val EXTRA_ID = "documento_id"

    /** El lector lee EXTRA_ID y pide el documento al repositorio. */
    fun intentLector(contexto: Context, documento: Documento): Intent =
        Intent(contexto, PdfActivity::class.java).putExtra(EXTRA_ID, documento.id)
}

val Activity.repositorio: RepositorioDocumentos get() = (application as LectorApp).repositorio
