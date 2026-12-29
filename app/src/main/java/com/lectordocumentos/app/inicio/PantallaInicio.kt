package com.lectordocumentos.app.inicio

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lectordocumentos.app.R
import com.lectordocumentos.app.nucleo.Documento

private const val PLAZO_DESHACER_MS = 5_000L

/** [accionesExtra] se dibuja al final de la barra superior (menú, actualizaciones...). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PantallaInicio(
    inicio: InicioViewModel,
    importacion: ImportacionViewModel,
    alAbrir: (Documento) -> Unit,
    accionesExtra: @Composable () -> Unit = {},
) {
    val documentos by inicio.documentos.collectAsStateWithLifecycle()
    val quitado by inicio.quitado.collectAsStateWithLifecycle()
    val estado by importacion.estado.collectAsStateWithLifecycle()

    val elegirPdf = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) importacion.importar(uri)
    }
    LaunchedEffect(estado) {
        val listo = estado as? EstadoImportacion.Listo ?: return@LaunchedEffect
        importacion.terminar()
        alAbrir(listo.documento)
    }

    val avisos = remember { SnackbarHostState() }
    AvisoQuitado(quitado, avisos, inicio::deshacer)
    // Con lectores de pantalla el sistema puede pedir más tiempo para pulsar "Deshacer".
    val accesibilidad = LocalAccessibilityManager.current
    val quitar = { documento: Documento ->
        val plazo = accesibilidad?.calculateRecommendedTimeoutMillis(
            PLAZO_DESHACER_MS, containsText = true, containsControls = true,
        ) ?: PLAZO_DESHACER_MS
        inicio.quitar(documento, plazo)
    }

    val lista = rememberLazyListState()
    val botonExtendido by remember { derivedStateOf { lista.firstVisibleItemIndex == 0 } }
    val barra = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(barra.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.inicio_titulo)) },
                actions = { accionesExtra() },
                scrollBehavior = barra,
            )
        },
        snackbarHost = { SnackbarHost(avisos) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text(stringResource(R.string.inicio_abrir_pdf)) },
                icon = {
                    Icon(
                        painterResource(R.drawable.inicio_ic_abrir),
                        // Plegado, el botón se queda sin texto que leer.
                        contentDescription = if (botonExtendido) null else stringResource(R.string.inicio_abrir_pdf),
                    )
                },
                expanded = botonExtendido,
                onClick = { elegirPdf.launch(arrayOf("application/pdf")) },
            )
        },
    ) { margenes ->
        val actuales = documentos
        when {
            actuales == null -> Unit // Dura milisegundos: mejor vacío que un parpadeo.
            actuales.isEmpty() -> SinDocumentos(Modifier.padding(margenes))
            else -> {
                var ahora by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LifecycleResumeEffect(Unit) {
                    ahora = System.currentTimeMillis()
                    onPauseOrDispose { }
                }
                LazyColumn(
                    state = lista,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = margenes.calculateTopPadding(),
                        // Deja sitio para que el botón no tape el último documento.
                        bottom = margenes.calculateBottomPadding() + 96.dp,
                    ),
                ) {
                    items(actuales, key = { it.id }, contentType = { "documento" }) { documento ->
                        FilaDocumento(
                            documento = documento,
                            ahora = ahora,
                            miniaturas = inicio.miniaturas,
                            alAbrir = {
                                inicio.marcarAbierto(documento)
                                alAbrir(documento)
                            },
                            alQuitar = { quitar(documento) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        }
    }

    DialogoImportacion(estado, importacion)
}

@Composable
private fun AvisoQuitado(quitado: Documento?, avisos: SnackbarHostState, alDeshacer: () -> Unit) {
    val mensaje = stringResource(R.string.inicio_quitado)
    val deshacer = stringResource(R.string.inicio_deshacer)
    // El plazo lo lleva el ViewModel; al acabar, "quitado" pasa a null y esto retira el aviso.
    LaunchedEffect(quitado) {
        if (quitado == null) return@LaunchedEffect
        val resultado = avisos.showSnackbar(mensaje, deshacer, duration = SnackbarDuration.Indefinite)
        if (resultado == SnackbarResult.ActionPerformed) alDeshacer()
    }
}

@Composable
private fun SinDocumentos(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 40.dp, vertical = 96.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painterResource(R.drawable.inicio_ic_documento),
            contentDescription = null,
            modifier = Modifier.size(72.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(24.dp))
        Text(
            stringResource(R.string.inicio_vacio_titulo),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.inicio_vacio_texto),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun DialogoImportacion(estado: EstadoImportacion, importacion: ImportacionViewModel) {
    when (estado) {
        EstadoImportacion.Abriendo -> if (trasBreveEspera()) {
            AlertDialog(
                onDismissRequest = importacion::terminar,
                confirmButton = {
                    TextButton(importacion::terminar) { Text(stringResource(R.string.inicio_cancelar)) }
                },
                text = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.inicio_abriendo), style = MaterialTheme.typography.bodyLarge)
                    }
                },
            )
        }

        is EstadoImportacion.Fallo -> AlertDialog(
            onDismissRequest = importacion::terminar,
            title = { Text(stringResource(R.string.inicio_error_titulo)) },
            text = { Text(estado.mensaje) },
            confirmButton = {
                TextButton(importacion::reintentar) { Text(stringResource(R.string.inicio_reintentar)) }
            },
            dismissButton = {
                TextButton(importacion::terminar) { Text(stringResource(R.string.inicio_cerrar)) }
            },
        )

        else -> Unit
    }
}
