package com.lectordocumentos.app.pdf

import android.annotation.SuppressLint
import android.graphics.RectF
import android.os.Bundle
import android.os.DeadObjectException
import android.util.SparseArray
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.pdf.ExperimentalPdfApi
import androidx.pdf.PdfDocument
import androidx.pdf.PdfPoint
import androidx.pdf.content.ExternalLink
import androidx.pdf.event.PdfTrackingEvent
import androidx.pdf.event.RequestFailureEvent
import androidx.pdf.exceptions.RequestFailedException
import androidx.pdf.selection.ContextMenuComponent
import androidx.pdf.selection.PdfSelectionMenuKeys
import androidx.pdf.view.PdfView
import androidx.pdf.viewer.fragment.PdfViewerFragment
import kotlin.math.roundToInt
import androidx.pdf.R as PdfR
import androidx.pdf.viewer.fragment.R as VisorR

/** Visor de Jetpack sin herramientas de edición, con control propio de toques, márgenes y página. */
@OptIn(ExperimentalPdfApi::class)
class VisorPdfFragment : PdfViewerFragment() {

    interface Oyente {
        fun alCargar(paginas: Int, miniaturas: MiniaturasPaginas)
        /** La página en la que se abre ya está dibujada. */
        fun alDibujar()
        fun alFallar(error: Throwable)
        /** Las páginas visibles se han quedado sin dibujar por un fallo del motor. */
        fun alFallarDibujo()
        fun alPedirClave(visible: Boolean)
        fun alPulsarEnlace(direccion: String)
        fun alCambiarPagina(pagina: Int)
        fun alDesplazar()
        fun alTocar()
        fun alCambiarBusqueda(activa: Boolean)
    }

    private val oyente get() = activity as? Oyente
    private var visor: PdfView? = null
    private var margenSuperior = 0
    private var margenInferior = 0

    /** Página en la que abrir; deja de estar pendiente cuando ya está dibujada. */
    private var paginaInicial: Int? = null
    private var dibujado = false

    /**
     * Página elegida por programa. Se mantiene como actual hasta que el usuario mueva el documento:
     * las últimas páginas pueden no llegar nunca a la parte alta de la pantalla.
     */
    private var paginaFijada: Int? = null
    private var enlacePulsado = false

    /** Espacio que ocupan las barras; el contenido pasa por debajo, pero no empieza tapado. */
    fun fijarMargenes(superior: Int, inferior: Int, teclado: Boolean) {
        margenSuperior = superior
        margenInferior = inferior
        aplicarMargenes()
        // Dentro del panel de búsqueda, para que su fondo llegue hasta el borde.
        view?.findViewById<ViewGroup>(VisorR.id.pdfSearchView)?.getChildAt(0)
            ?.updatePadding(bottom = if (teclado) 0 else inferior)
    }

    private fun aplicarMargenes() {
        visor?.updatePadding(top = margenSuperior, bottom = margenInferior)
    }

    /** Hay que llamarla antes de fijar [documentUri]. */
    fun prepararPagina(pagina: Int) {
        paginaInicial = pagina.takeIf { it > 0 }
    }

    fun irAPagina(pagina: Int) {
        val v = visor ?: return
        val total = v.pdfDocument?.pageCount ?: return
        val destino = pagina.coerceIn(0, total - 1)
        paginaFijada = destino
        // scrollToPosition centra el punto: medio visor por debajo del borde deja la página arriba.
        val altoUtil = v.height - v.paddingTop - v.paddingBottom
        v.scrollToPosition(PdfPoint(destino, v.width / 2f / v.zoom, altoUtil / 2f / v.zoom))
        oyente?.alCambiarPagina(destino)
    }

    /** Avisa una sola vez, cuando la página ya está dibujada o si tarda demasiado. */
    fun irAPagina(pagina: Int, alLlegar: () -> Unit) {
        val v = visor ?: return alLlegar()
        irAPagina(pagina)
        val espera = object : ViewTreeObserver.OnPreDrawListener, Runnable {
            private var hecho = false

            override fun onPreDraw(): Boolean {
                val aLaVista = pagina in v.firstVisiblePage until v.firstVisiblePage + v.visiblePagesCount
                if (aLaVista && paginasDibujadas(v)) run()
                return true
            }

            override fun run() {
                if (hecho) return
                hecho = true
                v.viewTreeObserver.removeOnPreDrawListener(this)
                v.removeCallbacks(this)
                alLlegar()
            }
        }
        v.postDelayed(espera, LIMITE_SALTO_MS)
        v.viewTreeObserver.addOnPreDrawListener(espera)
        v.invalidate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let { prepararPagina(it.getInt(CLAVE_PAGINA)) }
        // El diálogo de contraseña de la biblioteca ignora el gesto de volver.
        childFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentStarted(fm: FragmentManager, f: Fragment) {
                    if (f !is DialogFragment) return
                    f.isCancelable = true
                    f.dialog?.setCanceledOnTouchOutside(false)
                    f.dialog?.findViewById<TextView>(PdfR.id.password)?.let(::enviarUnaVez)
                    oyente?.alPedirClave(true)
                }

                override fun onFragmentStopped(fm: FragmentManager, f: Fragment) {
                    if (f is DialogFragment) oyente?.alPedirClave(false)
                }
            },
            false,
        )
    }

    /** Con Intro la biblioteca envía la contraseña dos veces y la segunda anula la primera. */
    private fun enviarUnaVez(campo: TextView) = campo.setOnKeyListener { _, tecla, evento ->
        if (tecla != KeyEvent.KEYCODE_ENTER) return@setOnKeyListener false
        if (evento.action == KeyEvent.ACTION_UP) campo.onEditorAction(EditorInfo.IME_ACTION_DONE)
        true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        paginaInicial?.let { outState.putInt(CLAVE_PAGINA, it) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val buscador = view.findViewById<View>(VisorR.id.pdfSearchView)
        // La biblioteca no avisa cuando cierra ella misma la búsqueda.
        view.viewTreeObserver.addOnGlobalLayoutListener { oyente?.alCambiarBusqueda(buscador.isVisible) }
    }

    @SuppressLint("RestrictedApi")
    override fun onPdfViewCreated(pdfView: PdfView) {
        visor = pdfView
        pdfView.clipToPadding = false
        pdfView.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        // Con teclado físico, Android oscurecería la página entera para señalar el foco.
        pdfView.defaultFocusHighlightEnabled = false
        // Ya hay un indicador de página propio: el de la biblioteca se dibuja fuera de la pantalla.
        pdfView.fastScrollPageIndicatorMarginEnd = -10_000
        aplicarMargenes()

        // Sustituyen a los de la biblioteca, que ocultan las barras con cualquier desplazamiento.
        pdfView.setOnScrollChangeListener { _, _, y, _, yAnterior ->
            if (dibujado && y != yAnterior) oyente?.alDesplazar()
        }
        val toques = GestureDetector(pdfView.context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                alTocarPagina(pdfView)
                return false
            }
        })
        pdfView.setOnTouchListener { _, evento ->
            toques.onTouchEvent(evento)
            false
        }
        pdfView.addOnGestureStateChangedListener(object : PdfView.OnGestureStateChangedListener {
            override fun onGestureStateChanged(newState: Int) {
                if (newState == PdfView.GESTURE_STATE_INTERACTING) paginaFijada = null
            }
        })
        pdfView.addOnViewportChangedListener(SeguimientoVista(pdfView))
        pdfView.requestFailedListener = object : PdfView.EventListener {
            @SuppressLint("RestrictedApi")
            override fun onEvent(event: PdfTrackingEvent) {
                // El visor no reintenta por su cuenta: quedarían páginas en blanco, estas u otras más adelante.
                val fallo = (event as? RequestFailureEvent)?.exception as? RequestFailedException
                val motorCaido = fallo?.throwable is DeadObjectException
                pdfView.post {
                    if (visor === pdfView && (motorCaido || !paginasDibujadas(pdfView))) oyente?.alFallarDibujo()
                }
            }
        }
        // Fuera las acciones que el sistema deduce del texto: abrirían direcciones sin preguntar.
        pdfView.addSelectionMenuItemPreparer(object : PdfView.SelectionMenuItemPreparer {
            override fun onPrepareSelectionMenuItems(components: MutableList<ContextMenuComponent>) {
                components.removeAll { it.key == PdfSelectionMenuKeys.SmartActionKey }
            }
        })
        dibujado = false
        pdfView.viewTreeObserver.addOnPreDrawListener(EsperaDibujo(pdfView))
    }

    override fun onDestroyView() {
        super.onDestroyView()
        visor = null
    }

    /**
     * Cierto cuando todas las páginas visibles tienen su imagen. Es la única señal del visor sobre lo
     * que hay en pantalla de verdad; está marcada como interna porque la usan sus propias pruebas.
     */
    @SuppressLint("RestrictedApi", "VisibleForTests")
    private fun paginasDibujadas(v: PdfView) = v.arePagesFullyRendered()

    /** Antes de cada fotograma comprueba si ya se puede enseñar el documento, en la página debida. */
    private inner class EsperaDibujo(private val v: PdfView) : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (visor !== v) {
                quitar()
            } else if (v.pdfDocument != null && v.isVisible && v.width > 0 && enSuPagina() && paginasDibujadas(v)) {
                quitar()
                paginaInicial = null
                dibujado = true
                oyente?.alDibujar()
            }
            return true
        }

        private fun enSuPagina(): Boolean {
            val pagina = paginaInicial ?: return true
            if (paginaFijada == null) {
                // Hasta conocer la primera página el zoom es 1 y no se puede calcular la posición.
                if (v.zoom != 1f || paginasDibujadas(v)) irAPagina(pagina)
                return false
            }
            return paginaFijada in v.firstVisiblePage until v.firstVisiblePage + v.visiblePagesCount
        }

        private fun quitar() = v.viewTreeObserver.removeOnPreDrawListener(this)
    }

    private fun alTocarPagina(v: PdfView) {
        if (isTextSearchActive) {
            view?.findFocus()?.clearFocus()
            return
        }
        if (v.currentSelection != null) return // este toque solo quita la selección
        // El visor procesa el toque justo después: se espera a saber si era un enlace.
        enlacePulsado = false
        val y = v.scrollY
        v.postDelayed({ if (!enlacePulsado && v.scrollY == y) oyente?.alTocar() }, 40)
    }

    override fun onRequestImmersiveMode(enterImmersive: Boolean) {
        // Sin llamar a super: es quien muestra el botón de anotar.
    }

    override fun onLoadDocumentSuccess(document: PdfDocument) {
        oyente?.alCargar(
            document.pageCount,
            MiniaturasPaginas(document, enUso = { pagina ->
                // Con holgura: el visor también tiene abiertas las páginas vecinas.
                visor?.let { pagina in it.firstVisiblePage - 3..it.firstVisiblePage + it.visiblePagesCount + 3 } ?: false
            }),
        )
    }

    override fun onLoadDocumentError(error: Throwable) {
        oyente?.alFallar(error)
    }

    override fun onLinkClicked(externalLink: ExternalLink): Boolean {
        enlacePulsado = true
        oyente?.alPulsarEnlace(externalLink.uri.toString())
        return true
    }

    private inner class SeguimientoVista(private val v: PdfView) : PdfView.OnViewportChangedListener {
        private var zoomPrevio = 0f
        private var resto = 0f

        override fun onViewportChanged(
            firstVisiblePage: Int,
            visiblePagesCount: Int,
            pageLocations: SparseArray<RectF>,
            zoomLevel: Float,
        ) {
            corregirZoom(zoomLevel)
            if (!dibujado || (paginaFijada != null && !isTextSearchActive)) return
            paginaActual(firstVisiblePage + visiblePagesCount - 1)?.let { oyente?.alCambiarPagina(it) }
        }

        /** La página que cruza el primer cuarto de la pantalla, o la última al llegar al final. */
        private fun paginaActual(ultimaVisible: Int): Int? {
            val x = v.width / 2f
            val fondo = (v.height - v.paddingBottom).toFloat()
            val ultima = (v.pdfDocument?.pageCount ?: 0) - 1
            if (ultimaVisible == ultima && v.scrollY > 0 && v.viewToPdfPoint(x, fondo) == null) return ultima
            return v.viewToPdfPoint(x, v.paddingTop + (fondo - v.paddingTop) / 4)?.pageNum
        }

        /**
         * PdfView no descuenta el margen superior al hacer zoom y el contenido se escurre bajo los
         * dedos; aquí se compensa ese desplazamiento.
         */
        private fun corregirZoom(zoom: Float) {
            val previo = zoomPrevio
            zoomPrevio = zoom
            if (previo == 0f || previo == zoom) return
            if (v.gestureState == PdfView.GESTURE_STATE_IDLE || v.scrollY <= 0) {
                resto = 0f
                return
            }
            val exacto = resto - v.paddingTop * (zoom / previo - 1)
            val entero = exacto.roundToInt()
            resto = exacto - entero
            if (entero != 0) v.scrollBy(0, entero)
        }
    }

    private companion object {
        const val CLAVE_PAGINA = "pagina_inicial"
        const val LIMITE_SALTO_MS = 4_000L
    }
}
