package com.lectordocumentos.app.pdf

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lectordocumentos.app.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

val ALTO_BARRA = 56.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InterfazLector(
    estado: EstadoLector,
    alVolver: () -> Unit,
    alBuscar: () -> Unit,
    alCompartir: () -> Unit,
    alIrAPagina: (Int) -> Unit,
    /** Como la anterior, pero avisa cuando la página ya está dibujada. */
    alPrepararPagina: (Int, () -> Unit) -> Unit,
    /** La vista en bloque tapa el documento. */
    alTaparDocumento: (Boolean) -> Unit,
    alAbrirEnlace: (EnlaceExterno) -> Unit,
) {
    var pidiendoPagina by rememberSaveable { mutableStateOf(false) }
    var viendoPaginas by rememberSaveable { mutableStateOf(false) }
    val miniaturas = estado.miniaturas
    val enBloque = viendoPaginas && estado.dibujado && miniaturas != null && estado.error == null
    // Lo que queda debajo no debe leerse con TalkBack.
    val oculto = if (enBloque) Modifier.clearAndSetSemantics {} else Modifier

    Box(Modifier.fillMaxSize()) {
        if (!estado.dibujado) PantallaCarga()
        AnimatedVisibility(
            visible = estado.barrasVisibles,
            modifier = oculto,
            enter = slideInVertically { -it },
            exit = slideOutVertically { -it },
        ) {
            BarraSuperior(estado, alVolver, { viendoPaginas = true }, alBuscar, alCompartir) { pidiendoPagina = true }
        }
        IndicadorPagina(
            estado,
            oculto
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                .padding(bottom = 12.dp),
        )
        AnimatedVisibility(enBloque, enter = fadeIn(), exit = fadeOut()) {
            if (miniaturas == null) return@AnimatedVisibility
            DisposableEffect(Unit) {
                alTaparDocumento(true)
                onDispose { alTaparDocumento(false) }
            }
            BackHandler(enBloque) { viendoPaginas = false }
            VistaPaginas(miniaturas, estado.total, estado.pagina, alCerrar = { viendoPaginas = false }) {
                alPrepararPagina(it) { viendoPaginas = false }
            }
        }
        estado.error?.let { PantallaError(stringResource(it), alVolver) }
    }

    if (pidiendoPagina && estado.dibujado) {
        DialogoPagina(estado.total, alCerrar = { pidiendoPagina = false }) {
            pidiendoPagina = false
            alIrAPagina(it)
        }
    }
    estado.enlace?.let { enlace ->
        DialogoEnlace(enlace, alCerrar = { estado.enlace = null }) {
            estado.enlace = null
            alAbrirEnlace(enlace)
        }
    }
}

/** Tapa el visor, que mientras prepara una página la enseña en blanco. */
@Composable
private fun PantallaCarga() {
    val descripcion = stringResource(R.string.pdf_cargando)
    Surface(Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.semantics { contentDescription = descripcion })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BarraSuperior(
    estado: EstadoLector,
    alVolver: () -> Unit,
    alVerPaginas: () -> Unit,
    alBuscar: () -> Unit,
    alCompartir: () -> Unit,
    alPedirPagina: () -> Unit,
) {
    var menuAbierto by remember { mutableStateOf(false) }
    val huecos = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier
                .windowInsetsPadding(huecos.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .fillMaxWidth()
                .height(ALTO_BARRA)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BotonIcono(R.drawable.pdf_ic_atras, R.string.pdf_volver, onClick = alVolver)
            Text(
                estado.nombre,
                Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (estado.total > 1) {
                BotonIcono(R.drawable.pdf_ic_paginas, R.string.pdf_ver_paginas, estado.dibujado, alVerPaginas)
            }
            BotonIcono(R.drawable.pdf_ic_buscar, R.string.pdf_buscar, estado.dibujado, alBuscar)
            Box {
                BotonIcono(R.drawable.pdf_ic_mas, R.string.pdf_mas_opciones, estado.dibujado) { menuAbierto = true }
                DropdownMenu(menuAbierto, onDismissRequest = { menuAbierto = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.pdf_ir_a_pagina)) },
                        onClick = { menuAbierto = false; alPedirPagina() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.pdf_compartir)) },
                        onClick = { menuAbierto = false; alCompartir() },
                    )
                }
            }
        }
    }
}

@Composable
internal fun BotonIcono(
    @DrawableRes icono: Int,
    @StringRes descripcion: Int,
    activo: Boolean = true,
    onClick: () -> Unit,
) {
    IconButton(onClick, enabled = activo) {
        Icon(painterResource(icono), contentDescription = stringResource(descripcion))
    }
}

/** Acompaña a las barras y aparece un momento al desplazarse. */
@Composable
private fun IndicadorPagina(estado: EstadoLector, modifier: Modifier) {
    var desplazando by remember { mutableStateOf(false) }
    LaunchedEffect(estado) {
        snapshotFlow { estado.desplazamientos }.drop(1).collectLatest {
            desplazando = true
            delay(1_200)
            desplazando = false
        }
    }
    AnimatedVisibility(
        visible = estado.dibujado && !estado.buscando && (estado.barrasVisibles || desplazando),
        modifier = modifier,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        val descripcion = stringResource(R.string.pdf_indicador_descripcion, estado.pagina + 1, estado.total)
        Surface(
            // Va sobre la página, que es clara también con el tema oscuro.
            color = Color.Black.copy(alpha = 0.7f),
            contentColor = Color.White,
            shape = CircleShape,
        ) {
            Text(
                stringResource(R.string.pdf_indicador, estado.pagina + 1, estado.total),
                Modifier
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .semantics { contentDescription = descripcion },
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun DialogoPagina(total: Int, alCerrar: () -> Unit, alElegir: (Int) -> Unit) {
    var texto by rememberSaveable { mutableStateOf("") }
    val pagina = texto.toIntOrNull()?.takeIf { it in 1..total }
    val foco = remember { FocusRequester() }
    val confirmar = { if (pagina != null) alElegir(pagina - 1) }
    AlertDialog(
        onDismissRequest = alCerrar,
        title = { Text(stringResource(R.string.pdf_ir_a_pagina_titulo)) },
        text = {
            OutlinedTextField(
                value = texto,
                onValueChange = { nuevo -> texto = nuevo.filter(Char::isDigit).take(6) },
                modifier = Modifier.focusRequester(foco),
                singleLine = true,
                isError = texto.isNotEmpty() && pagina == null,
                supportingText = { Text(stringResource(R.string.pdf_rango_paginas, total)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { confirmar() }),
            )
            LaunchedEffect(Unit) { foco.requestFocus() }
        },
        confirmButton = {
            TextButton(confirmar, enabled = pagina != null) { Text(stringResource(R.string.pdf_ir)) }
        },
        dismissButton = { TextButton(alCerrar) { Text(stringResource(R.string.pdf_cancelar)) } },
    )
}

/** Enseña adónde lleva de verdad un enlace: el texto del documento puede decir otra cosa. */
@Composable
private fun DialogoEnlace(enlace: EnlaceExterno, alCerrar: () -> Unit, alAbrir: () -> Unit) {
    val destacado = SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
    AlertDialog(
        onDismissRequest = alCerrar,
        title = { Text(stringResource(R.string.pdf_enlace_titulo)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                Text(
                    buildAnnotatedString {
                        append(enlace.direccion)
                        if (!enlace.sitio.isEmpty()) addStyle(destacado, enlace.sitio.first, enlace.sitio.last + 1)
                    },
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (enlace.enganoso) Aviso(R.string.pdf_enlace_enganoso)
                if (enlace.sinCifrar) Aviso(R.string.pdf_enlace_sin_cifrar)
            }
        },
        confirmButton = { TextButton(alAbrir) { Text(stringResource(R.string.pdf_enlace_abrir)) } },
        dismissButton = { TextButton(alCerrar) { Text(stringResource(R.string.pdf_cancelar)) } },
    )
}

@Composable
private fun Aviso(@StringRes texto: Int) =
    Text(stringResource(texto), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun PantallaError(mensaje: String, alVolver: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.pdf_error_titulo),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            Text(mensaje, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            Button(alVolver) { Text(stringResource(R.string.pdf_volver)) }
        }
    }
}
