package com.lectordocumentos.app.pdf

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lectordocumentos.app.R
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Todas las páginas en pequeño, para moverse deprisa por documentos largos. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VistaPaginas(
    miniaturas: MiniaturasPaginas,
    total: Int,
    actual: Int,
    alCerrar: () -> Unit,
    alElegir: (Int) -> Unit,
) {
    // Un poco antes de la actual, para que no quede pegada arriba.
    val lista = rememberLazyGridState(initialFirstVisibleItemIndex = (actual - 3).coerceAtLeast(0))
    // Ya elegida, el motor queda libre para preparar la página de verdad.
    var elegida by remember { mutableStateOf<Int?>(null) }
    val lados = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val abajo = WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding()

    Surface(Modifier.fillMaxSize()) {
        Column {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(
                    Modifier
                        .windowInsetsPadding(lados.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .fillMaxWidth()
                        .height(ALTO_BARRA)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BotonIcono(R.drawable.pdf_ic_atras, R.string.pdf_volver_lectura, onClick = alCerrar)
                    Text(
                        stringResource(R.string.pdf_paginas),
                        Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        stringResource(R.string.pdf_indicador, actual + 1, total),
                        Modifier.padding(end = 12.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Box(Modifier.fillMaxSize().windowInsetsPadding(lados.only(WindowInsetsSides.Horizontal))) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(104.dp),
                    modifier = Modifier.fillMaxSize(),
                    state = lista,
                    contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 16.dp + abajo),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(total, key = { it }) { pagina ->
                        CeldaPagina(miniaturas, pagina, pagina == actual, cargar = elegida == null) {
                            if (elegida == null) {
                                elegida = pagina
                                alElegir(pagina)
                            }
                        }
                    }
                }
                TiradorRapido(lista, total, Modifier.padding(top = 8.dp, bottom = 8.dp + abajo))
            }
        }
    }
}

@Composable
private fun CeldaPagina(
    miniaturas: MiniaturasPaginas,
    pagina: Int,
    esActual: Boolean,
    cargar: Boolean,
    alTocar: () -> Unit,
) {
    var imagen by remember(miniaturas) { mutableStateOf(miniaturas.enMemoria(pagina)) }
    var fallida by remember(miniaturas) { mutableStateOf(false) }
    LaunchedEffect(miniaturas, cargar) {
        if (imagen != null || !cargar) return@LaunchedEffect
        imagen = miniaturas.obtener(pagina)
        fallida = imagen == null
    }
    val colores = MaterialTheme.colorScheme
    val descripcion = stringResource(R.string.pdf_pagina_n, pagina + 1)
    Column(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = alTocar)
            .semantics {
                contentDescription = descripcion
                selected = esActual
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Todas las celdas miden lo mismo aunque las páginas no: así la lista no da saltos al cargar.
        Box(Modifier.fillMaxWidth().aspectRatio(PROPORCION_A4), contentAlignment = Alignment.Center) {
            val borde = if (esActual) Modifier.border(3.dp, colores.primary, ESQUINAS)
            else Modifier.border(1.dp, colores.outlineVariant, ESQUINAS)
            val dibujo = imagen
            if (dibujo == null) {
                Box(
                    Modifier.fillMaxSize().clip(ESQUINAS).background(colores.surfaceContainerHigh).then(borde),
                    contentAlignment = Alignment.Center,
                ) {
                    if (fallida) {
                        Icon(
                            painterResource(R.drawable.inicio_ic_documento),
                            contentDescription = null,
                            tint = colores.onSurfaceVariant,
                        )
                    }
                }
            } else {
                Image(
                    remember(dibujo) { dibujo.asImageBitmap() },
                    contentDescription = null,
                    modifier = Modifier
                        .aspectRatio(
                            dibujo.width / dibujo.height.toFloat(),
                            matchHeightConstraintsFirst = dibujo.width < dibujo.height * PROPORCION_A4,
                        )
                        .clip(ESQUINAS)
                        .then(borde),
                    contentScale = ContentScale.FillBounds,
                )
            }
        }
        Text(
            "${pagina + 1}",
            Modifier.padding(vertical = 4.dp).clearAndSetSemantics {},
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (esActual) FontWeight.Bold else null,
            color = if (esActual) colores.primary else colores.onSurfaceVariant,
        )
    }
}

/** Tirador lateral para recorrer cientos de páginas de un gesto; dice por cuál se va. */
@Composable
private fun BoxScope.TiradorRapido(lista: LazyGridState, total: Int, modifier: Modifier) {
    val recorrido by remember(total) { derivedStateOf { total - lista.layoutInfo.visibleItemsInfo.size } }
    val util by remember(total) {
        derivedStateOf { lista.layoutInfo.visibleItemsInfo.size.let { it > 0 && total > it * 3 } }
    }
    if (!util) return
    val posicion by remember(total) {
        derivedStateOf {
            if (lista.canScrollForward) (lista.firstVisibleItemIndex / recorrido.toFloat()).coerceIn(0f, 1f) else 1f
        }
    }
    var arrastre by remember { mutableFloatStateOf(0f) }
    var arrastrando by remember { mutableStateOf(false) }
    val tareas = rememberCoroutineScope()

    BoxWithConstraints(modifier.align(Alignment.TopEnd).fillMaxHeight()) {
        val alto = with(LocalDensity.current) { (maxHeight - ALTO_TIRADOR).toPx() }.coerceAtLeast(1f)
        val estadoArrastre = rememberDraggableState { avance ->
            arrastre = (arrastre + avance / alto).coerceIn(0f, 1f)
            tareas.launch { lista.scrollToItem((arrastre * recorrido).roundToInt()) }
        }
        Row(
            Modifier.offset { IntOffset(0, ((if (arrastrando) arrastre else posicion) * alto).roundToInt()) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (arrastrando) {
                Surface(color = MaterialTheme.colorScheme.primary, shape = CircleShape) {
                    Text(
                        stringResource(R.string.pdf_pagina_n, lista.firstVisibleItemIndex + 1),
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            Box(
                Modifier
                    .size(32.dp, ALTO_TIRADOR)
                    .systemGestureExclusion()
                    .draggable(
                        estadoArrastre,
                        Orientation.Vertical,
                        startDragImmediately = true,
                        onDragStarted = { arrastre = posicion; arrastrando = true },
                        onDragStopped = { arrastrando = false },
                    )
                    .padding(end = 4.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    Modifier
                        .width(if (arrastrando) 8.dp else 6.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            }
        }
    }
}

private const val PROPORCION_A4 = 0.707f
private val ESQUINAS = RoundedCornerShape(4.dp)
private val ALTO_TIRADOR = 56.dp