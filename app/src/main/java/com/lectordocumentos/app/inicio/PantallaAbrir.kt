package com.lectordocumentos.app.inicio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lectordocumentos.app.R
import kotlinx.coroutines.delay

@Composable
fun PantallaAbrir(estado: EstadoImportacion, alReintentar: () -> Unit, alCerrar: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (estado) {
                EstadoImportacion.Abriendo -> if (trasBreveEspera()) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.inicio_abriendo), style = MaterialTheme.typography.titleMedium)
                    TextButton(alCerrar) { Text(stringResource(R.string.inicio_cancelar)) }
                }

                is EstadoImportacion.Fallo -> {
                    Icon(
                        painterResource(R.drawable.inicio_ic_documento),
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(stringResource(R.string.inicio_error_titulo), style = MaterialTheme.typography.titleLarge)
                    Text(
                        estado.mensaje,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(alCerrar) { Text(stringResource(R.string.inicio_cerrar)) }
                        if (estado.sePuedeReintentar) {
                            Button(alReintentar) { Text(stringResource(R.string.inicio_reintentar)) }
                        }
                    }
                }

                else -> Unit
            }
        }
    }
}

/** La mayoría de copias son instantáneas: el progreso solo aparece si de verdad hay que esperar. */
@Composable
fun trasBreveEspera(): Boolean {
    val visible by produceState(false) {
        delay(250)
        value = true
    }
    return visible
}
