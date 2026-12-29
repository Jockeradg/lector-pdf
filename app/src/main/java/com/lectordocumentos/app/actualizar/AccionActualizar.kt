package com.lectordocumentos.app.actualizar

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lectordocumentos.app.BuildConfig
import com.lectordocumentos.app.R

/** Menú de la barra superior con «Buscar actualización». No pinta nada si no hay repositorio configurado. */
@Composable
fun AccionActualizar() {
    if (BuildConfig.REPO_GITHUB.isEmpty()) return

    val contexto = LocalContext.current
    val hayNueva by Actualizador.hayNueva.collectAsStateWithLifecycle()
    var abierto by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_START) { Actualizador.buscarEnSilencio(contexto) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { Actualizador.alVolver(contexto) }

    Box {
        IconButton(onClick = { abierto = true }) {
            BadgedBox(badge = { if (hayNueva) Badge() }) {
                Icon(
                    painterResource(R.drawable.actualizar_mas),
                    stringResource(if (hayNueva) R.string.actualizar_menu_nueva else R.string.actualizar_menu),
                )
            }
        }
        DropdownMenu(expanded = abierto, onDismissRequest = { abierto = false }) {
            DropdownMenuItem(
                text = {
                    Text(stringResource(if (hayNueva) R.string.actualizar_hay_nueva else R.string.actualizar_buscar))
                },
                onClick = {
                    abierto = false
                    Actualizador.buscar(contexto)
                },
            )
        }
    }
    DialogoActualizar()
}

@Composable
private fun DialogoActualizar() {
    val contexto = LocalContext.current
    val estado by Actualizador.estado.collectAsStateWithLifecycle()

    when (val actual = estado) {
        Estado.Reposo -> Unit
        Estado.Buscando -> Dialogo(R.string.actualizar_buscando, cerrar = R.string.actualizar_cancelar) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        Estado.AlDia -> Dialogo(R.string.actualizar_al_dia) {
            Text(stringResource(R.string.actualizar_al_dia_detalle, BuildConfig.VERSION_NAME))
        }
        is Estado.Disponible -> Dialogo(
            R.string.actualizar_disponible,
            cerrar = R.string.actualizar_ahora_no,
            accion = R.string.actualizar_instalar,
            alAceptar = { Actualizador.actualizar(contexto, actual.publicacion) },
        ) {
            val megas = actual.publicacion.tamano / 1_000_000f
            Text(stringResource(R.string.actualizar_disponible_detalle, actual.publicacion.version, megas))
            if (actual.publicacion.notas.isNotEmpty()) Text(actual.publicacion.notas)
        }
        is Estado.FaltaPermiso -> Dialogo(
            R.string.actualizar_permiso,
            cerrar = R.string.actualizar_cancelar,
            accion = R.string.actualizar_abrir_ajustes,
            alAceptar = { abrirAjustes(contexto) },
        ) { Text(stringResource(R.string.actualizar_permiso_detalle)) }
        is Estado.Descargando -> Dialogo(R.string.actualizar_descargando, cerrar = R.string.actualizar_cancelar) {
            val progreso by Actualizador.progreso.collectAsStateWithLifecycle()
            Text(stringResource(R.string.actualizar_descargando_detalle, actual.version, (progreso * 100).toInt()))
            LinearProgressIndicator(progress = { progreso }, modifier = Modifier.fillMaxWidth())
        }
        Estado.Instalando -> Dialogo(R.string.actualizar_instalando, cerrar = null) {
            Text(stringResource(R.string.actualizar_instalando_detalle))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        is Estado.Confirmar -> {
            // Se abre desde la pantalla visible: Android bloquea las que se lanzan en segundo plano.
            LaunchedEffect(actual) {
                if (!actual.mostrada) {
                    Actualizador.confirmacionMostrada(actual)
                    contexto.startActivity(actual.pantalla)
                }
            }
            Dialogo(
                R.string.actualizar_confirmar,
                cerrar = R.string.actualizar_cancelar,
                accion = R.string.actualizar_continuar,
                alAceptar = { contexto.startActivity(actual.pantalla) },
            ) { Text(stringResource(R.string.actualizar_confirmar_detalle)) }
        }
        is Estado.Fallo -> Dialogo(
            R.string.actualizar_error,
            accion = R.string.actualizar_reintentar,
            alAceptar = { Actualizador.buscar(contexto) },
        ) { Text(stringResource(actual.mensaje)) }
    }
}

/** Sin botón de [cerrar], el diálogo no se puede descartar. */
@Composable
private fun Dialogo(
    @StringRes titulo: Int,
    @StringRes cerrar: Int? = R.string.actualizar_cerrar,
    @StringRes accion: Int? = null,
    alAceptar: () -> Unit = {},
    contenido: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (cerrar != null) Actualizador.cerrar() },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(titulo)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { contenido() }
        },
        dismissButton = cerrar?.let {
            { TextButton(onClick = Actualizador::cerrar) { Text(stringResource(it)) } }
        },
        confirmButton = {
            if (accion != null) TextButton(onClick = alAceptar) { Text(stringResource(accion)) }
        },
    )
}

private fun abrirAjustes(contexto: Context) {
    contexto.startActivity(
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${contexto.packageName}".toUri()),
    )
}
