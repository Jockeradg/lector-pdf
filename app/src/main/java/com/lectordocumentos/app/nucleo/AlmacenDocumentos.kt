package com.lectordocumentos.app.nucleo

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

private const val TAMANO_COLA = 2048

/** Copias de los PDF y su índice. No depende de Android para poder probarlo en la JVM. */
class AlmacenDocumentos(
    private val carpeta: File,
    private val carpetaMiniaturas: File,
    private val maximo: Int = 50,
    private val reloj: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val archivoIndice = File(carpeta, "indice.json")
    private val candado = Mutex()

    /** null hasta que se lee el índice. */
    private val estado = MutableStateFlow<List<Documento>?>(null)

    val recientes: Flow<List<Documento>> = flow {
        conDocumentos { }
        emitAll(estado.filterNotNull())
    }

    suspend fun obtener(id: String): Documento? =
        conDocumentos { lista -> lista.find { it.id == id }?.takeIf(::estaEntero) }

    suspend fun marcarAbierto(id: String) = cambiar(id) { it.copy(abiertoEn = reloj()) }

    suspend fun guardarPagina(id: String, pagina: Int) =
        cambiar(id) { it.copy(pagina = pagina.coerceAtLeast(0)) }

    suspend fun eliminar(id: String) = conDocumentos { lista ->
        val documento = lista.find { it.id == id } ?: return@conDocumentos
        borrarCopia(documento)
        guardarSiSePuede(lista - documento)
    }

    /**
     * Copia [entrada] a un temporal y solo lo publica cuando está completo y es un PDF. No cierra
     * [entrada]; sus fallos de lectura se propagan como IOException. Si la copia parece cortada
     * lanza [CopiaIncompleta]; repetirla con esa huella acepta un archivo raro pero idéntico.
     */
    suspend fun importar(
        entrada: InputStream,
        nombre: String?,
        tamanoDeclarado: Long = -1,
        huellaDudosa: String? = null,
    ): Documento = withContext(io) {
        conDocumentos { } // Antes de crear el temporal: la primera carga borra los que encuentre.
        val temporal = escribiendo { File.createTempFile("copia", ".tmp", carpeta) }
        try {
            val id = copiar(entrada, temporal, tamanoDeclarado, huellaDudosa)
            conDocumentos { lista -> publicar(temporal, id, limpiarNombre(nombre), lista) }
        } finally {
            temporal.delete()
        }
    }

    /** Devuelve el SHA-256 del contenido, que hace de identificador. */
    private suspend fun copiar(entrada: InputStream, destino: File, declarado: Long, huellaDudosa: String?): String {
        val resumen = MessageDigest.getInstance("SHA-256")
        val bufer = ByteArray(128 * 1024)
        var cola = ByteArray(0)
        var total = 0L
        escribiendo { FileOutputStream(destino) }.use { salida ->
            // Una tubería puede entregar pocos bytes por lectura: se reúne la cabecera completa.
            var leidos = entrada.readNBytes(bufer, 0, BYTES_CABECERA)
            if (leidos == 0) throw CopiaIncompleta(null)
            if (!tieneCabeceraPdf(bufer, leidos)) throw ErrorImportacion("Este archivo no es un PDF.")
            while (leidos > 0) {
                currentCoroutineContext().ensureActive()
                resumen.update(bufer, 0, leidos)
                escribiendo { salida.write(bufer, 0, leidos) }
                total += leidos
                cola = ultimos(cola + bufer.copyOfRange(maxOf(0, leidos - TAMANO_COLA), leidos))
                leidos = entrada.read(bufer)
            }
            escribiendo {
                salida.fd.sync()
                if (destino.length() != total) throw IOException("Faltan bytes en el disco")
            }
        }
        val huella = resumen.digest().joinToString("") { "%02x".format(it) }
        val faltanBytes = total < declarado
        val sinFinal = !tieneFinalPdf(cola)
        // Hay PDF válidos sin %%EOF y apps que declaran mal el tamaño. Con una sola señal se pide
        // otra copia, y si llega idéntica es que el archivo es así.
        val dudosa = faltanBytes || (sinFinal && total != declarado)
        if ((faltanBytes && sinFinal) || (dudosa && huella != huellaDudosa)) throw CopiaIncompleta(huella)
        return huella
    }

    private fun publicar(temporal: File, id: String, nombre: String?, lista: List<Documento>): Documento {
        val anterior = lista.find { it.id == id }
        val documento = Documento(
            id = id,
            nombre = nombre ?: anterior?.nombre ?: NOMBRE_POR_DEFECTO,
            archivo = archivoDe(id),
            tamano = temporal.length(),
            abiertoEn = reloj(),
            pagina = anterior?.pagina ?: 0,
        )
        val ordenados = listOf(documento) +
            lista.filter { it.id != id }.sortedByDescending { it.abiertoEn }
        escribiendo {
            mover(temporal, documento.archivo)
            try {
                guardar(ordenados.take(maximo))
            } catch (e: IOException) {
                if (anterior == null) documento.archivo.delete()
                throw e
            }
        }
        ordenados.drop(maximo).forEach(::borrarCopia)
        return documento
    }

    private suspend fun cambiar(id: String, cambio: (Documento) -> Documento) = conDocumentos { lista ->
        val nueva = lista.map { if (it.id == id) cambio(it) else it }
        if (nueva != lista) guardarSiSePuede(nueva.sortedByDescending { it.abiertoEn })
    }

    private suspend fun <T> conDocumentos(bloque: (List<Documento>) -> T): T = withContext(io) {
        candado.withLock { bloque(estado.value ?: cargar().also { estado.value = it }) }
    }

    private fun cargar(): List<Documento> {
        carpeta.mkdirs()
        val texto = try {
            archivoIndice.readText()
        } catch (_: IOException) {
            ""
        }
        val (conocidos, danados) = Indice.leer(texto, ::archivoDe).partition(::estaEntero)
        danados.forEach(::borrarCopia)

        val archivos = carpeta.listFiles().orEmpty()
        archivos.filter { it.name.endsWith(".tmp") }.forEach { it.delete() }

        // Copias completas que el índice perdió (cierre inesperado o índice dañado).
        val ids = conocidos.mapTo(HashSet()) { it.id }
        val recuperados = archivos
            .filter { it.extension == "pdf" && esIdValido(it.nameWithoutExtension) && it.nameWithoutExtension !in ids }
            .map { Documento(it.nameWithoutExtension, NOMBRE_POR_DEFECTO, it, it.length(), it.lastModified()) }

        val todos = (conocidos + recuperados).sortedByDescending { it.abiertoEn }
        todos.drop(maximo).forEach(::borrarCopia)
        val lista = todos.take(maximo)

        val vigentes = lista.mapTo(HashSet()) { it.id }
        carpetaMiniaturas.listFiles().orEmpty()
            .filter { it.nameWithoutExtension !in vigentes }
            .forEach { it.delete() }
        return lista
    }

    private fun archivoDe(id: String) = File(carpeta, "$id.pdf")

    private fun estaEntero(documento: Documento) =
        documento.archivo.isFile && documento.archivo.length() == documento.tamano

    private fun borrarCopia(documento: Documento) {
        documento.archivo.delete()
        archivoMiniatura(carpetaMiniaturas, documento.id).delete()
    }

    private fun guardar(lista: List<Documento>) {
        val temporal = File(carpeta, "indice.tmp")
        FileOutputStream(temporal).use {
            it.write(Indice.escribir(lista).toByteArray())
            it.fd.sync()
        }
        mover(temporal, archivoIndice)
        estado.value = lista
    }

    /** Perder una página guardada no merece un error: el cambio vale al menos hasta cerrar la app. */
    private fun guardarSiSePuede(lista: List<Documento>) {
        try {
            guardar(lista)
        } catch (_: IOException) {
            estado.value = lista
        }
    }

    private fun mover(origen: File, destino: File) {
        Files.move(origen.toPath(), destino.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    /** Distingue los fallos de nuestro almacenamiento de los de la app que envía el archivo. */
    private inline fun <T> escribiendo(bloque: () -> T): T = try {
        bloque()
    } catch (e: IOException) {
        throw ErrorImportacion("No se ha podido guardar el documento. Comprueba que queda espacio libre en el teléfono.", e)
    }

    private fun ultimos(datos: ByteArray) = datos.copyOfRange(maxOf(0, datos.size - TAMANO_COLA), datos.size)
}

fun archivoMiniatura(carpeta: File, id: String) = File(carpeta, "$id.webp")
