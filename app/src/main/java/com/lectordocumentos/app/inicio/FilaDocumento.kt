package com.lectordocumentos.app.inicio

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lectordocumentos.app.R
import com.lectordocumentos.app.nucleo.Documento
import com.lectordocumentos.app.nucleo.Miniaturas
import com.lectordocumentos.app.nucleo.fechaRelativa
import com.lectordocumentos.app.nucleo.tamanoLegible

@Composable
fun FilaDocumento(
    documento: Documento,
    ahora: Long,
    miniaturas: Miniaturas,
    alAbrir: () -> Unit,
    alQuitar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Sin rememberSaveable: si se deshace, la fila debe volver en su sitio y no deslizada.
    val umbral = SwipeToDismissBoxDefaults.positionalThreshold
    val deslizar = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, umbral) }
    SwipeToDismissBox(
        state = deslizar,
        modifier = modifier,
        onDismiss = { alQuitar() },
        backgroundContent = {
            if (deslizar.dismissDirection != SwipeToDismissBoxValue.Settled) {
                FondoQuitar(alInicio = deslizar.dismissDirection == SwipeToDismissBoxValue.StartToEnd)
            }
        },
    ) {
        var menu by remember { mutableStateOf(false) }
        Box(Modifier.background(MaterialTheme.colorScheme.surface)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = alAbrir,
                        onLongClick = { menu = true },
                        onLongClickLabel = stringResource(R.string.inicio_opciones),
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Miniatura(documento, miniaturas)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        documento.nombre.sinExtension(),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        remember(documento, ahora) {
                            "${fechaRelativa(documento.abiertoEn, ahora)} · ${tamanoLegible(documento.tamano)}"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(R.string.inicio_pagina, documento.pagina + 1),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.inicio_quitar)) },
                    leadingIcon = { Icon(painterResource(R.drawable.inicio_ic_quitar), contentDescription = null) },
                    onClick = {
                        menu = false
                        alQuitar()
                    },
                )
            }
        }
    }
}

private fun String.sinExtension() =
    if (length > 4 && endsWith(".pdf", ignoreCase = true)) dropLast(4) else this

@Composable
private fun FondoQuitar(alInicio: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 24.dp),
        contentAlignment = if (alInicio) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        Icon(
            painterResource(R.drawable.inicio_ic_quitar),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
private fun Miniatura(documento: Documento, miniaturas: Miniaturas) {
    var imagen by remember(documento.id) { mutableStateOf(miniaturas.enMemoria(documento)) }
    val ciclo = LocalLifecycleOwner.current
    LaunchedEffect(documento.id, ciclo) {
        if (imagen != null) return@LaunchedEffect
        // Solo con esta pantalla delante: al abrir el lector se cancelan las pendientes.
        ciclo.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (imagen == null) imagen = miniaturas.obtener(documento)
        }
    }
    val forma = RoundedCornerShape(6.dp)
    val actual = imagen
    Box(
        modifier = Modifier
            .size(52.dp, 68.dp)
            .clip(forma)
            .background(if (actual == null) MaterialTheme.colorScheme.surfaceContainerHigh else Color.White)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, forma),
        contentAlignment = Alignment.Center,
    ) {
        if (actual == null) {
            Icon(
                painterResource(R.drawable.inicio_ic_documento),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Image(
                remember(actual) { actual.asImageBitmap() },
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}
