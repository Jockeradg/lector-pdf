package com.lectordocumentos.app.nucleo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream

class AlmacenDocumentosTest {
    @get:Rule val temporal = TemporaryFolder()
    private lateinit var carpeta: File
    private lateinit var miniaturas: File
    private var hora = 1_000L

    @Before fun preparar() {
        carpeta = File(temporal.root, "documentos")
        miniaturas = temporal.newFolder("miniaturas")
    }

    /** Cada llamada equivale a reiniciar la app sobre los mismos archivos. */
    private fun almacen(maximo: Int = 50) = AlmacenDocumentos(carpeta, miniaturas, maximo, { hora++ })

    private fun pdf(texto: String) = "%PDF-1.7\n$texto\n%%EOF".toByteArray()

    private suspend fun AlmacenDocumentos.importar(texto: String, nombre: String? = "$texto.pdf") =
        importar(pdf(texto).inputStream(), nombre)

    private suspend fun errorAl(bloque: suspend () -> Unit): Throwable {
        try {
            bloque()
        } catch (e: Exception) {
            return e
        }
        throw AssertionError("Debía fallar")
    }

    private fun copias() = carpeta.listFiles().orEmpty().filter { it.name != "indice.json" }

    @Test fun `importa y conserva los datos al reiniciar`(): Unit = runBlocking {
        val a = almacen()
        val uno = a.importar("uno")
        a.importar("dos")
        a.guardarPagina(uno.id, 7)
        a.marcarAbierto(uno.id)

        val lista = almacen().recientes.first()
        assertEquals(listOf("uno.pdf", "dos.pdf"), lista.map { it.nombre })
        assertEquals(7, lista[0].pagina)
        assertTrue(pdf("uno").contentEquals(lista[0].archivo.readBytes()))
    }

    @Test fun `el mismo contenido no se duplica y conserva la pagina`(): Unit = runBlocking {
        val a = almacen()
        val primero = a.importar("igual", "viejo.pdf")
        a.guardarPagina(primero.id, 4)
        val segundo = a.importar("igual", "nuevo.pdf")
        assertEquals(primero.id, segundo.id)
        assertEquals(4, segundo.pagina)
        assertEquals("nuevo.pdf", segundo.nombre)
        assertEquals("nuevo.pdf", a.importar("igual", null).nombre)
        assertEquals(1, a.recientes.first().size)
        assertEquals(1, copias().size)
    }

    @Test fun `el nombre nunca decide la ruta`(): Unit = runBlocking {
        val doc = almacen().importar("x", "../../fuera.pdf")
        assertEquals(carpeta, doc.archivo.parentFile)
        assertEquals("${doc.id}.pdf", doc.archivo.name)
    }

    @Test fun `rechaza lo vacio y lo que no es PDF sin dejar restos`(): Unit = runBlocking {
        val a = almacen()
        assertTrue(errorAl { a.importar(ByteArray(0).inputStream(), "a.pdf") } is CopiaIncompleta)
        assertTrue(errorAl { a.importar("<html>".toByteArray().inputStream(), "a.pdf") } is ErrorImportacion)
        assertTrue(copias().isEmpty())
        assertTrue(a.recientes.first().isEmpty())
    }

    @Test fun `nunca acepta una copia corta y sin final`(): Unit = runBlocking {
        val a = almacen()
        val cortado = "%PDF-1.7 a medias".toByteArray()
        val error = errorAl { a.importar(cortado.inputStream(), "a.pdf", 5_000) } as CopiaIncompleta
        assertTrue(errorAl { a.importar(cortado.inputStream(), "a.pdf", 5_000, error.huella) } is CopiaIncompleta)
        assertTrue(copias().isEmpty())
    }

    @Test fun `una copia dudosa se acepta si se repite identica`(): Unit = runBlocking {
        val a = almacen()
        val sinFinal = "%PDF-1.7 raro".toByteArray()
        // Sin tamaño conocido y sin %%EOF; y con un tamaño declarado por encima del real.
        for ((datos, declarado) in listOf(sinFinal to -1L, pdf("a") to 99_999L)) {
            val error = errorAl { a.importar(datos.inputStream(), "a.pdf", declarado) } as CopiaIncompleta
            assertEquals(error.huella, a.importar(datos.inputStream(), "a.pdf", declarado, error.huella).id)
        }
        // Si el tamaño coincide no hay duda.
        a.importar("%PDF-1.7 otro".toByteArray().inputStream(), "a.pdf", 13)
    }

    @Test fun `un corte de lectura se propaga y no deja restos`(): Unit = runBlocking {
        val cortado = object : InputStream() {
            val inicio = pdf("x".repeat(3000)).inputStream()
            var enviados = 0
            override fun read(): Int = if (enviados++ < 2000) inicio.read() else throw IOException("corte")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b[off] = read().toByte()
                return 1
            }
        }
        assertEquals("corte", errorAl { almacen().importar(cortado, "a.pdf") }.message)
        assertTrue(copias().isEmpty())
    }

    @Test fun `cancelar detiene la copia y borra el temporal`(): Unit = runBlocking {
        val empezada = CompletableDeferred<Unit>()
        val infinito = object : InputStream() {
            var enviados = 0
            override fun read(): Int = "%PDF-".getOrElse(enviados++) { 'x' }.code
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                for (i in 0 until len) b[off + i] = read().toByte()
                if (enviados > 300_000) {
                    empezada.complete(Unit)
                    Thread.sleep(5)
                }
                return len
            }
        }
        val tarea = launch(Dispatchers.Default) { almacen().importar(infinito, "a.pdf") }
        empezada.await()
        tarea.cancelAndJoin()
        assertTrue(copias().isEmpty())
    }

    @Test fun `al superar el maximo borra las copias mas antiguas`(): Unit = runBlocking {
        val a = almacen(maximo = 2)
        val uno = a.importar("uno")
        val dos = a.importar("dos")
        a.marcarAbierto(uno.id)
        a.importar("tres")
        assertEquals(listOf("tres.pdf", "uno.pdf"), a.recientes.first().map { it.nombre })
        assertFalse(dos.archivo.exists())
        assertEquals(2, copias().size)
    }

    @Test fun `eliminar borra copia y miniatura`(): Unit = runBlocking {
        val a = almacen()
        val doc = a.importar("uno")
        val miniatura = archivoMiniatura(miniaturas, doc.id).apply { writeText("x") }
        a.eliminar(doc.id)
        assertNull(a.obtener(doc.id))
        assertFalse(doc.archivo.exists())
        assertFalse(miniatura.exists())
        assertTrue(almacen().recientes.first().isEmpty())
    }

    @Test fun `con el indice danado recupera las copias y limpia los temporales`(): Unit = runBlocking {
        val doc = almacen().importar("uno")
        File(carpeta, "indice.json").writeText("{\"documentos\":[{")
        File(carpeta, "copia123.tmp").writeText("a medias")
        val lista = almacen().recientes.first()
        assertEquals(listOf(doc.id), lista.map { it.id })
        assertFalse(File(carpeta, "copia123.tmp").exists())
    }

    @Test fun `nunca entrega una copia que cambio de tamano`(): Unit = runBlocking {
        val a = almacen()
        val doc = a.importar("uno")
        doc.archivo.writeText("%PDF-")
        assertNull(a.obtener(doc.id))
        assertTrue(almacen().recientes.first().isEmpty())
        assertFalse(doc.archivo.exists())
    }

    @Test fun `el indice ignora entradas no validas`() {
        val bueno = "a".repeat(64)
        val texto = """{"documentos":[5,{"id":"../x"},{"id":"$bueno","pagina":-3},{"id":"$bueno"}]}"""
        val lista = Indice.leer(texto) { File(it) }
        assertEquals(listOf(bueno), lista.map { it.id })
        assertEquals(0, lista[0].pagina)
        assertEquals(NOMBRE_POR_DEFECTO, lista[0].nombre)
        listOf("", "[]", "null", "{\"documentos\":3}").forEach { assertTrue(Indice.leer(it) { i -> File(i) }.isEmpty()) }
    }
}
