"""Genera los PDF de prueba (sintéticos) en pruebas/pdfs/ y comprueba cada uno.

    python generar_pdfs.py            todos
    python generar_pdfs.py una clave  solo esos
"""
import io
import logging
import os
import random
import re
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter
from pypdf import PdfReader, PdfWriter
from reportlab import rl_config
from reportlab.lib.colors import yellow
from reportlab.lib.pagesizes import A3, A4, A5, landscape
from reportlab.lib.utils import ImageReader
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFError, TTFont
from reportlab.pdfgen.canvas import Canvas

import hostiles
from casos import ABRE, CARPETA, CASOS, CLAVE, CLAVE_PEDIDA, DESTINOS, MUTADOS, RESISTE
from tira import dibujar

rl_config.useA85 = 0  # flujos binarios: archivos un 20 % menores
FRASE = "El lector debe mostrar este texto con nitidez y sin saltos al desplazarse. "


def nuevo(tamano=A4):
    memoria = io.BytesIO()
    return memoria, Canvas(memoria, pagesize=tamano, pageCompression=1, invariant=1)


def pagina(c, ancho, alto, numero, titulo):
    c.setPageSize((ancho, alto))
    dibujar(c, ancho, alto, numero)
    letra = ancho / 42
    c.setFont("Helvetica-Bold", letra * 1.4)
    c.drawString(ancho * 0.08, alto - ancho * 0.07, titulo)
    c.setFont("Helvetica", letra)
    y = alto - ancho * 0.17
    while y > ancho * 0.09:
        c.drawString(ancho * 0.08, y, FRASE)
        y -= ancho * 0.19
    c.drawCentredString(ancho / 2, ancho * 0.025, f"Página {numero}")


def simple(paginas, titulo="Documento de prueba", tamanos=(A4,)):
    memoria, c = nuevo()
    for n in range(1, paginas + 1):
        ancho, alto = tamanos[(n - 1) % len(tamanos)]
        pagina(c, ancho, alto, n, f"{titulo} - {n}")
        c.showPage()
    c.save()
    return memoria.getvalue()


def largo():
    memoria, c = nuevo()
    ancho, alto = A4
    total = CASOS["largo"].paginas
    for n in range(1, total + 1):
        pagina(c, ancho, alto, n, f"Documento largo - {n}")
        c.bookmarkPage(f"p{n}")
        if n == 1 or n % 50 == 0:
            c.addOutlineEntry(f"Sección en la página {n}", f"p{n}", level=0)
        if n == 1:
            for i, destino in enumerate((100, 300, total)):
                y = alto * 0.09 + i * 14
                c.drawString(60, y, f"Ir a la página {destino}")
                c.linkRect("", f"p{destino}", (60, y - 3, 220, y + 11), relative=0)
            c.drawString(300, alto * 0.09, "https://example.com")
            c.linkURL("https://example.com", (300, alto * 0.09 - 3, 420, alto * 0.09 + 11), relative=0)
        c.showPage()
    c.save()
    return memoria.getvalue()


def primera_blanca():
    memoria, c = nuevo()
    c.showPage()  # página 1 realmente vacía
    for n in (2, 3):
        pagina(c, *A4, n, f"Tras la página en blanco - {n}")
        c.showPage()
    c.save()
    return memoria.getvalue()


def escaneado():
    memoria, c = nuevo()
    azar = random.Random(1)
    for n in range(1, CASOS["escaneado"].paginas + 1):
        hoja = Image.new("L", (1240, 1754), 238)
        d = ImageDraw.Draw(hoja)
        for y in range(120, 1650, 34):
            x = 110
            while x < 1050:
                largo_palabra = azar.randint(20, 110)
                d.rectangle((x, y, x + largo_palabra, y + 11), fill=azar.randint(30, 90))
                x += largo_palabra + 14
        hoja = hoja.rotate(azar.uniform(-1.2, 1.2), fillcolor=215).filter(ImageFilter.GaussianBlur(0.8))
        jpeg = io.BytesIO()
        hoja.save(jpeg, "JPEG", quality=45)
        jpeg.seek(0)
        c.drawImage(ImageReader(jpeg), 0, 0, *A4)
        dibujar(c, *A4, n)
        c.showPage()
    c.save()
    return memoria.getvalue()


def cifrado(usuario, algoritmo):
    escritor = PdfWriter(clone_from=io.BytesIO(simple(2, "Documento cifrado")))
    escritor.encrypt(usuario, "otra-clave", algorithm=algoritmo)
    salida = io.BytesIO()
    escritor.write(salida)
    return salida.getvalue()


def xref_danado():
    datos = simple(3, "Índice interno dañado")
    datos = re.sub(rb"(\d{10}) (\d{5}) n", rb"0000000007 \2 n", datos)
    return re.sub(rb"startxref\s+\d+", b"startxref\n99999999", datos)


def truncado():
    datos = simple(10, "Truncado")
    corte = datos[:min(datos.index(b"/Type /Catalog"), len(datos) // 2)]
    assert b"/Catalog" not in corte and corte.startswith(b"%PDF-")
    return corte


def basura():
    # El lector de PDF admite la cabecera dentro de los primeros 1024 bytes.
    return b"HTTP/1.1 200 OK\r\nX-Basura: " + b"x" * 200 + b"\r\n\r\n" + simple(2, "Basura delante")


def formulario():
    memoria, c = nuevo()
    ancho, alto = A4
    pagina(c, ancho, alto, 1, "Formulario")
    f = c.acroForm
    f.textfield(name="nombre", value="Texto de ejemplo", x=60, y=75, width=200, height=20)
    f.checkbox(name="acepto", x=290, y=75, size=20, checked=True)
    f.choice(name="color", value="Rojo", options=["Rojo", "Verde"], x=340, y=75, width=100, height=20)
    c.showPage()
    pagina(c, ancho, alto, 2, "Anotaciones")
    c.highlightAnnotation("Resaltado", (48, alto - 105, 300, alto - 90), Color=yellow.rgb(),
                          QuadPoints=[48, alto - 90, 300, alto - 90, 48, alto - 105, 300, alto - 105])
    c.textAnnotation("Nota de prueba", (450, 75, 470, 95))
    c.linkURL("https://example.com", (60, 60, 200, 80), relative=0)
    c.showPage()
    c.save()
    return memoria.getvalue()


def grande():
    # Ruido: no se puede comprimir, así que cada página pesa unos 3 MB.
    memoria, c = nuevo()
    azar = random.Random(2)
    lado = 1024
    for n in range(1, CASOS["grande"].paginas + 1):
        c.drawImage(ImageReader(Image.frombytes("RGB", (lado, lado), azar.randbytes(lado * lado * 3))),
                    60, 60, 475, 475)
        dibujar(c, *A4, n)
        c.showPage()
    c.save()
    return memoria.getvalue()


def alfabetos():
    fuentes = Path(os.environ.get("WINDIR", "/usr/share")) / "fonts"
    textos = [
        ("arial.ttf", "Ελληνικά: το γρήγορο καφέ αλεπού"),
        ("arial.ttf", "Русский: быстрая проверка чтения"),
        ("arial.ttf", "\u05e2\u05d1\u05e8\u05d9\u05ea"[::-1]),
        ("msgothic.ttc", "日本語: 文書を読む"),
        ("simsun.ttc", "中文: 阅读文档"),
        ("malgun.ttf", "한국어: 문서 읽기"),
    ]
    memoria, c = nuevo()
    ancho, alto = A4
    dibujar(c, ancho, alto, 1)
    y, puestos = alto - 100, 0
    for archivo, texto in textos:
        try:
            pdfmetrics.registerFont(TTFont(archivo, str(fuentes / archivo)))
        except (TTFError, OSError) as e:
            print(f"   aviso: sin {archivo} ({e})")
            continue
        c.setFont(archivo, 22)
        c.drawString(60, y, texto)
        y -= 113
        puestos += 1
    if not puestos:
        # Fuera de Windows: la que trae reportlab. No tiene otros alfabetos, pero sí va incrustada.
        pdfmetrics.registerFont(TTFont("Vera", "Vera.ttf"))
        c.setFont("Vera", 22)
        c.drawString(60, y, "Fuente incrustada: camión, ñandú, 1234")
    c.showPage()
    c.save()
    return memoria.getvalue()


GENERADORES = {
    "una": lambda: simple(1),
    "largo": largo,
    "primera_blanca": primera_blanca,
    "escaneado": escaneado,
    "mixto": lambda: simple(6, "Tamaños mixtos", (landscape(A4), A4, A5, landscape(A3), (300, 900), (900, 300))),
    "enorme": lambda: simple(1, "Página enorme", ((2100, 2100),)),  # cartel de 74 x 74 cm
    "clave": lambda: cifrado(CLAVE, "AES-256"),
    "clave128": lambda: cifrado(CLAVE, "AES-128"),
    "propietario": lambda: cifrado("", "AES-128"),
    "xref": xref_danado,
    "truncado": truncado,
    "vacio": lambda: b"",
    "texto": lambda: ("Esto es un archivo de texto, no un PDF.\n" * 20).encode(),
    "nombre": lambda: simple(1, "Nombre especial"),
    "nombre_largo": lambda: simple(1, "Nombre largo"),
    "basura": basura,
    "formulario": formulario,
    "grande": grande,
    "alfabetos": alfabetos,
    "activo": lambda: hostiles.activo(simple(2, "Acciones automáticas")),
    "enlaces": lambda: hostiles.enlaces(simple(1, "Enlaces"), DESTINOS),
    "bomba": hostiles.bomba,
    "bucle": hostiles.bucle,
    "anidado": hostiles.anidado,
}
BASES_MUTADAS = (escaneado, formulario, alfabetos, lambda: simple(4))
GENERADORES |= {f"mutado{n}": lambda n=n: hostiles.mutado(BASES_MUTADAS[n % len(BASES_MUTADAS)](), n)
                for n in range(1, MUTADOS + 1)}


def comprobar(clave, ruta):
    """Abre el archivo con pypdf y confirma que es lo que el catálogo dice."""
    caso = CASOS[clave]
    if caso.esperado == RESISTE:
        assert ruta.read_bytes().startswith(b"%PDF-")
        return
    if caso.esperado in (ABRE, CLAVE_PEDIDA):
        lector = PdfReader(ruta)
        if caso.esperado == CLAVE_PEDIDA:
            assert lector.is_encrypted and not lector.decrypt("mala") and lector.decrypt(CLAVE)
        assert len(lector.pages) == caso.paginas, len(lector.pages)
        lector.pages[-1].extract_text()
        if clave == "largo":
            assert len(lector.outline) == 13 and len(lector.pages[0]["/Annots"]) == 4
        if clave == "primera_blanca":
            assert not lector.pages[0].extract_text().strip() and "Página 2" in lector.pages[1].extract_text()
        if clave == "activo":
            raiz = lector.trailer["/Root"]
            assert raiz["/OpenAction"]["/S"] == "/JavaScript" and "/AA" in raiz and lector.attachments
        if clave == "enlaces":
            assert len(lector.pages[0]["/Annots"]) == len(DESTINOS)
        if clave == "propietario":
            assert lector.is_encrypted
        if clave == "formulario":
            assert len(lector.get_fields()) == 3 and len(lector.pages[1]["/Annots"]) == 3
    else:
        try:
            PdfReader(ruta).pages[0]
        except Exception:
            return
        raise AssertionError("se esperaba un archivo ilegible")


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    logging.getLogger("pypdf").setLevel(logging.CRITICAL)
    elegidos = sys.argv[1:] or list(CASOS)
    if malos := set(elegidos) - set(CASOS):
        sys.exit(f"No existen: {', '.join(sorted(malos))}. Hay: {', '.join(CASOS)}")
    CARPETA.mkdir(exist_ok=True)
    for clave in elegidos:
        ruta = CARPETA / CASOS[clave].archivo
        ruta.write_bytes(GENERADORES[clave]())
        comprobar(clave, ruta)
        print(f"{clave:13} {ruta.stat().st_size / 1024:10.1f} KB  {ruta.name}")


if __name__ == "__main__":
    main()
