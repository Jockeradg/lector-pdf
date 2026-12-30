package com.lectordocumentos.app.pdf

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.FileProvider
import androidx.core.os.OperationCanceledException
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat.Type
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.FragmentContainerView
import androidx.fragment.app.commitNow
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.lectordocumentos.app.R
import com.lectordocumentos.app.nucleo.Documento
import com.lectordocumentos.app.nucleo.Navegacion
import com.lectordocumentos.app.nucleo.repositorio
import com.lectordocumentos.app.tema.TemaLector
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lo que muestra la interfaz que flota sobre el documento. */
class EstadoLector {
    var nombre by mutableStateOf("")
    var pagina by mutableIntStateOf(0)
    /** 0 mientras el documento no está cargado. */
    var total by mutableIntStateOf(0)
    /** Páginas en pequeño del documento cargado. */
    var miniaturas by mutableStateOf<MiniaturasPaginas?>(null)
    /** La página en la que se abre ya está dibujada; hasta entonces se tapa el visor. */
    var dibujado by mutableStateOf(false)
    var barrasVisibles by mutableStateOf(true)
    var buscando by mutableStateOf(false)
    var desplazamientos by mutableIntStateOf(0)
    var error by mutableStateOf<Int?>(null)
    /** Enlace pulsado, a la espera de que se confirme. */
    var enlace by mutableStateOf<EnlaceExterno?>(null)
}

class PdfActivity : AppCompatActivity(), VisorPdfFragment.Oyente {

    private val estado = EstadoLector()
    private var documento: Documento? = null
    private var guardado: Job? = null
    private var limiteApertura: Job? = null
    private var recargas = 0
    private var ultimaRecarga = 0L
    private lateinit var raiz: FrameLayout

    private val visor get() = supportFragmentManager.findFragmentById(R.id.pdf_visor) as VisorPdfFragment

    private val volverDeBusqueda = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            visor.isTextSearchActive = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        contenerFallosDelMotor()
        // Sin esto el teclado desplaza la ventana entera; el buscador ya se aparta por su cuenta.
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val contenedor = FragmentContainerView(this).apply { id = R.id.pdf_visor }
        val interfaz = ComposeView(this).apply {
            setContent {
                TemaLector {
                    InterfazLector(
                        estado = estado,
                        alVolver = ::finish,
                        alBuscar = { visor.isTextSearchActive = true },
                        alCompartir = ::compartir,
                        alIrAPagina = { visor.irAPagina(it) },
                        alPrepararPagina = { pagina, alLlegar -> visor.irAPagina(pagina, alLlegar) },
                        alTaparDocumento = { tapado ->
                            contenedor.importantForAccessibility =
                                if (tapado) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                                else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                        },
                        alAbrirEnlace = ::abrirEnlace,
                    )
                }
            }
        }
        raiz = FrameLayout(this).apply {
            addView(contenedor)
            addView(interfaz)
        }
        setContentView(raiz)
        if (savedInstanceState == null) ponerVisor()

        ajustarMargenes(contenedor)
        onBackPressedDispatcher.addCallback(this, volverDeBusqueda)
        mostrarBarras(savedInstanceState?.getBoolean(CLAVE_BARRAS) ?: true)
        lifecycleScope.launch { abrir(restaurando = savedInstanceState != null) }
    }

    private fun ponerVisor() = supportFragmentManager.commitNow { replace(R.id.pdf_visor, VisorPdfFragment()) }

    private suspend fun abrir(restaurando: Boolean) {
        val doc = intent.getStringExtra(Navegacion.EXTRA_ID)?.let { repositorio.obtener(it) }
        val bytes = withContext(Dispatchers.IO) { doc?.archivo?.takeIf { it.isFile }?.length() }
        if (doc == null || bytes == null) return mostrarError(R.string.pdf_error_no_encontrado)
        if (bytes == 0L) return mostrarError(R.string.pdf_error_vacio)
        documento = doc
        estado.nombre = doc.nombre
        if (!restaurando) {
            estado.pagina = doc.pagina
            visor.prepararPagina(doc.pagina)
        }
        cargar(doc)
        repositorio.marcarAbierto(doc.id)
    }

    private fun cargar(doc: Documento) {
        val uri = Uri.fromFile(doc.archivo)
        // Tras recrear la actividad el visor conserva el documento y su posición.
        if (visor.documentUri != uri) visor.documentUri = uri
        vigilarApertura()
    }

    /** Un documento puede bloquear el motor sin que este llegue a fallar. */
    private fun vigilarApertura() {
        limiteApertura?.cancel()
        if (estado.dibujado) return
        limiteApertura = lifecycleScope.launch {
            // En segundo plano no cuenta: el sistema puede tener el motor congelado.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                delay(LIMITE_APERTURA_MS)
                mostrarError(R.string.pdf_error_lento)
            }
        }
    }

    /** Vuelve a abrir el documento donde estaba si el motor ha fallado, sin insistir para siempre. */
    override fun alFallarDibujo() {
        val doc = documento ?: return
        if (estado.error != null) return
        val ahora = SystemClock.elapsedRealtime()
        recargas = if (ahora - ultimaRecarga > OLVIDO_RECARGAS_MS) 1 else recargas + 1
        ultimaRecarga = ahora
        if (recargas > MAX_RECARGAS) {
            // Si es esta página la que rompe el motor, la próxima vez se empieza por el principio.
            estado.pagina = 0
            return mostrarError(R.string.pdf_error_danado)
        }
        estado.dibujado = false
        ponerVisor()
        ViewCompat.requestApplyInsets(raiz)
        visor.prepararPagina(estado.pagina)
        cargar(doc)
    }

    /**
     * El motor lee el PDF en un proceso aislado, pero la biblioteca deja sin capturar algunos errores
     * que este le devuelve, en sus hilos de trabajo. Aquí se tratan como un fallo del documento en
     * lugar de cerrar la aplicación; los del hilo principal siguen su curso normal.
     */
    private fun contenerFallosDelMotor() {
        val anterior = Thread.getDefaultUncaughtExceptionHandler()
        val propio = Thread.UncaughtExceptionHandler { hilo, error ->
            if (hilo === Looper.getMainLooper().thread || error !is Exception) {
                anterior?.uncaughtException(hilo, error)
            } else {
                Log.w("Lector", "Fallo del motor de PDF", error)
                runOnUiThread { if (!isDestroyed) alFallarDibujo() }
            }
        }
        Thread.setDefaultUncaughtExceptionHandler(propio)
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (Thread.getDefaultUncaughtExceptionHandler() === propio) Thread.setDefaultUncaughtExceptionHandler(anterior)
            }
        })
    }

    /**
     * Usa las medidas de las barras aunque estén ocultas: así entrar y salir de pantalla completa no
     * mueve el documento.
     */
    private fun ajustarMargenes(contenedor: FragmentContainerView) {
        val barra = (ALTO_BARRA.value * resources.displayMetrics.density).roundToInt()
        ViewCompat.setOnApplyWindowInsetsListener(raiz) { _, insets ->
            val barras = insets.getInsetsIgnoringVisibility(Type.systemBars())
            val recorte = insets.getInsetsIgnoringVisibility(Type.displayCutout())
            contenedor.updatePadding(left = max(barras.left, recorte.left), right = max(barras.right, recorte.right))
            visor.fijarMargenes(
                superior = max(barras.top, recorte.top) + barra,
                inferior = barras.bottom,
                teclado = insets.isVisible(Type.ime()),
            )
            insets
        }
    }

    private fun mostrarBarras(visibles: Boolean) {
        estado.barrasVisibles = visibles
        WindowCompat.getInsetsController(window, window.decorView).run {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (visibles) show(Type.systemBars()) else hide(Type.systemBars())
        }
    }

    private fun mostrarError(@StringRes mensaje: Int) {
        limiteApertura?.cancel()
        estado.error = mensaje
        mostrarBarras(true)
    }

    override fun alCargar(paginas: Int, miniaturas: MiniaturasPaginas) {
        estado.miniaturas = miniaturas
        estado.total = paginas
        estado.pagina = estado.pagina.coerceIn(0, paginas - 1)
    }

    override fun alDibujar() {
        limiteApertura?.cancel()
        estado.dibujado = true
    }

    override fun alPedirClave(visible: Boolean) {
        if (visible) limiteApertura?.cancel() else vigilarApertura()
    }

    override fun alFallar(error: Throwable) {
        when {
            // Solo se cancela al rechazar la petición de contraseña.
            error is OperationCanceledException -> finish()
            // La biblioteca presenta como error una carga que otra posterior ha sustituido.
            generateSequence(error) { it.cause }.any { it is CancellationException } -> Unit
            // Ha muerto el proceso del motor: puede ser pasajero.
            generateSequence(error) { it.cause }.any { it is RemoteException } -> alFallarDibujo()
            else -> mostrarError(R.string.pdf_error_danado)
        }
    }

    override fun alPulsarEnlace(direccion: String) {
        estado.enlace = analizarEnlace(direccion)
        if (estado.enlace == null) Toast.makeText(this, R.string.pdf_enlace_bloqueado, Toast.LENGTH_LONG).show()
    }

    private fun abrirEnlace(enlace: EnlaceExterno) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(enlace.direccion)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.pdf_enlace_no_disponible, Toast.LENGTH_SHORT).show()
        }
    }

    override fun alCambiarPagina(pagina: Int) {
        if (pagina == estado.pagina) return
        estado.pagina = pagina
        guardado?.cancel()
        guardado = lifecycleScope.launch {
            delay(800)
            guardarPagina()
        }
    }

    override fun alDesplazar() {
        estado.desplazamientos++
    }

    override fun alTocar() {
        // Con TalkBack las barras se quedan: si no, sus botones serían inalcanzables.
        val explorando = getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled
        mostrarBarras(explorando || !estado.barrasVisibles)
    }

    override fun alCambiarBusqueda(activa: Boolean) {
        if (activa == estado.buscando) return
        estado.buscando = activa
        volverDeBusqueda.isEnabled = activa
        if (activa) mostrarBarras(true)
    }

    private fun guardarPagina() {
        val doc = documento ?: return
        if (estado.total == 0) return
        val repo = repositorio
        val pagina = estado.pagina
        guardados.launch { repo.guardarPagina(doc.id, pagina) }
    }

    private fun compartir() {
        val doc = documento ?: return
        val nombre = if (doc.nombre.endsWith(".pdf", ignoreCase = true)) doc.nombre else "${doc.nombre}.pdf"
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.archivos", doc.archivo, nombre)
            val envio = Intent(Intent.ACTION_SEND)
                .setType("application/pdf")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            envio.clipData = ClipData.newRawUri(nombre, uri)
            startActivity(Intent.createChooser(envio, null))
        } catch (_: IllegalArgumentException) {
            Toast.makeText(this, R.string.pdf_compartir_error, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPause() {
        super.onPause()
        guardado?.cancel()
        guardarPagina()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(CLAVE_BARRAS, estado.barrasVisibles)
        outState.putInt(CLAVE_PAGINA, estado.pagina)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        estado.pagina = savedInstanceState.getInt(CLAVE_PAGINA)
    }

    private companion object {
        const val CLAVE_BARRAS = "barras"
        const val CLAVE_PAGINA = "pagina"
        const val MAX_RECARGAS = 3
        const val OLVIDO_RECARGAS_MS = 60_000L
        const val LIMITE_APERTURA_MS = 30_000L

        /** Sobrevive a la actividad para no perder la página al salir; de uno en uno para no desordenar. */
        val guardados = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    }
}
