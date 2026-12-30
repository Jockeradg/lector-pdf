"""PDF que imitan ataques, con cargas inofensivas: si algo se ejecutara, abriría example.com o un aviso."""
import io
import random
import re
import zlib

from pypdf import PdfWriter
from pypdf.generic import ArrayObject, DictionaryObject, NameObject, NumberObject, TextStringObject

N, S = NameObject, TextStringObject
GUION = "app.alert('CODIGO EJECUTADO'); app.launchURL('https://example.com/ejecutado', true); this.exportDataObject({cName:'nota.txt', nLaunch:2});"


def _dic(**claves):
    return DictionaryObject({N("/" + k): v for k, v in claves.items()})


def _guion():
    return _dic(S=N("/JavaScript"), JS=S(GUION))


def _uri(destino):
    return _dic(S=N("/URI"), URI=S(destino))


def _escribir(escritor):
    salida = io.BytesIO()
    escritor.write(salida)
    return salida.getvalue()


def activo(base):
    """JavaScript al abrir, por página y por nombre; programa externo; envío de formulario; archivo adjunto."""
    w = PdfWriter(clone_from=io.BytesIO(base))
    w.add_attachment("nota.txt", b"archivo incrustado de prueba")
    w.root_object[N("/Names")][N("/JavaScript")] = _dic(Names=ArrayObject([S("inicio"), _guion()]))
    lanzar = _dic(S=N("/Launch"), F=S("nota.txt"))
    enviar = _dic(S=N("/SubmitForm"), F=_dic(FS=N("/URL"), F=S("https://example.com/envio")), Flags=NumberObject(4))
    primera = _guion()
    primera[N("/Next")] = ArrayObject([lanzar, enviar, _uri("https://example.com/automatico")])
    w.root_object[N("/OpenAction")] = primera
    w.root_object[N("/AA")] = _dic(WC=_guion(), WS=_guion())
    for pagina in w.pages:
        pagina[N("/AA")] = _dic(O=_guion(), C=_guion())
    return _escribir(w)


def enlaces(base, destinos):
    """Enlaces a pantalla completa de ancho, uno por franja, de arriba abajo."""
    w = PdfWriter(clone_from=io.BytesIO(base))
    pagina = w.pages[0]
    ancho, alto = float(pagina.mediabox.width), float(pagina.mediabox.height)
    franja = alto / len(destinos)
    notas = ArrayObject()
    for i, destino in enumerate(destinos):
        accion = _dic(S=N("/Launch"), F=S("nota.txt")) if destino == "launch" else (
            _guion() if destino == "js" else _uri(destino))
        y = alto - franja * (i + 1)
        caja = ArrayObject([NumberObject(int(v)) for v in (0, y + 4, ancho, y + franja - 4)])
        notas.append(w._add_object(_dic(Type=N("/Annot"), Subtype=N("/Link"), Rect=caja, A=accion)))
    pagina[N("/Annots")] = notas
    return _escribir(w)


def _crudo(objetos):
    """PDF mínimo escrito a mano: {número: bytes del objeto}; el 1 es el catálogo."""
    salida, posiciones = io.BytesIO(b""), {}
    salida.write(b"%PDF-1.7\n")
    for n, cuerpo in sorted(objetos.items()):
        posiciones[n] = salida.tell()
        salida.write(b"%d 0 obj\n%s\nendobj\n" % (n, cuerpo))
    xref, total = salida.tell(), max(objetos) + 1
    salida.write(b"xref\n0 %d\n0000000000 65535 f \n" % total)
    for n in range(1, total):
        salida.write(b"%010d 00000 n \n" % posiciones[n])
    salida.write(b"trailer\n<</Size %d/Root 1 0 R>>\nstartxref\n%d\n%%%%EOF\n" % (total, xref))
    return salida.getvalue()


def _flujo(datos, extra=b""):
    return b"<<%s/Length %d>>\nstream\n%s\nendstream" % (extra, len(datos), datos)


PAGINA = b"<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Resources<</XObject<</X 5 0 R>>>>/Contents 4 0 R>>"


def bomba():
    """Imagen de 30000 x 30000: 1 MB comprimida, 900 MB al descomprimir."""
    c = zlib.compressobj(9)
    comprimido = b"".join(c.compress(bytes(30000 * 100)) for _ in range(300)) + c.flush()
    imagen = (b"/Type/XObject/Subtype/Image/Width 30000/Height 30000/BitsPerComponent 8"
              b"/ColorSpace/DeviceGray/Filter/FlateDecode")
    return _crudo({1: b"<</Type/Catalog/Pages 2 0 R>>", 2: b"<</Type/Pages/Kids[3 0 R]/Count 1>>", 3: PAGINA,
                   4: _flujo(b"q 500 0 0 700 40 60 cm /X Do Q"), 5: _flujo(comprimido, imagen)})


def bucle():
    """Un dibujo que se incluye a sí mismo y un árbol de páginas circular que declara millones."""
    forma = (b"/Type/XObject/Subtype/Form/BBox[0 0 595 842]/Resources<</XObject<</X 5 0 R>>>>")
    return _crudo({1: b"<</Type/Catalog/Pages 2 0 R>>", 2: b"<</Type/Pages/Kids[3 0 R 2 0 R]/Count 2000000000>>",
                   3: PAGINA, 4: _flujo(b"/X Do"), 5: _flujo(b"/X Do /X Do /X Do", forma)})


def mutado(base, semilla):
    """Altera números de la estructura y bytes de fuentes, imágenes y contenidos. Siempre igual para cada semilla."""
    azar = random.Random(semilla)
    datos = bytearray(base)
    numeros = [m.span() for m in re.finditer(rb"(?<=[ \[])\d+(?=[ \]/>\r\n])", base)]
    for inicio, fin in azar.sample(numeros, min(len(numeros), 4 + semilla)):
        datos[inicio:fin] = azar.choice((b"9", b"0")) * (fin - inicio)
    for m in re.finditer(rb"stream\r?\n(.+?)endstream", base, re.S):
        for _ in range(azar.randint(0, 6)):
            datos[azar.randrange(*m.span(1))] = azar.randrange(256)
    return bytes(datos)


def anidado():
    """Cien mil estructuras una dentro de otra, para agotar la pila."""
    return _crudo({1: b"<</Type/Catalog/Pages 2 0 R>>", 2: b"<</Type/Pages/Kids[3 0 R]/Count 1>>", 3: PAGINA,
                   4: _flujo(b"q " * 100000 + b"[" * 100000), 5: b"[" * 100000 + b"]" * 100000})
