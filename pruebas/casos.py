"""Catálogo de PDF de prueba, compartido por el generador y el probador."""
from pathlib import Path
from typing import NamedTuple

CARPETA = Path(__file__).resolve().parent / "pdfs"
CLAVE = "prueba"

ABRE, CLAVE_PEDIDA, ERROR = "abre", "clave", "error"
RESISTE = "resiste"  # vale abrirlo o dar un error claro, pero no cerrarse ni colgarse


class Caso(NamedTuple):
    archivo: str
    esperado: str
    paginas: int  # 0 si el archivo no es legible


CASOS = {
    "una": Caso("una_pagina.pdf", ABRE, 1),
    "largo": Caso("largo_600.pdf", ABRE, 600),
    "primera_blanca": Caso("primera_pagina_en_blanco.pdf", ABRE, 3),
    "escaneado": Caso("escaneado.pdf", ABRE, 6),
    "mixto": Caso("horizontal_y_mixto.pdf", ABRE, 6),
    "enorme": Caso("pagina_enorme.pdf", ABRE, 1),
    "clave": Caso("con_clave_aes256.pdf", CLAVE_PEDIDA, 2),
    "clave128": Caso("con_clave_aes128.pdf", CLAVE_PEDIDA, 2),
    "propietario": Caso("solo_clave_propietario.pdf", ABRE, 2),
    "xref": Caso("xref_danado.pdf", ABRE, 3),
    "truncado": Caso("truncado.pdf", ERROR, 0),
    "vacio": Caso("cero_bytes.pdf", ERROR, 0),
    "texto": Caso("texto_renombrado.pdf", ERROR, 0),
    "nombre": Caso("Año nuevo – factura nº 3 (canción) 📄 ñandú.pdf", ABRE, 1),
    "nombre_largo": Caso("nombre muy largo " + "con palabras repetidas " * 6 + "fin.pdf", ABRE, 1),
    "basura": Caso("basura_delante.pdf", ABRE, 2),
    "formulario": Caso("formulario_y_notas.pdf", ABRE, 2),
    "grande": Caso("grande_60mb.pdf", ABRE, 20),
    "alfabetos": Caso("otros_alfabetos.pdf", ABRE, 1),
    "activo": Caso("hostil_codigo_y_acciones.pdf", ABRE, 2),
    "enlaces": Caso("hostil_enlaces.pdf", ABRE, 1),
    "bomba": Caso("hostil_bomba.pdf", RESISTE, 1),
    "bucle": Caso("hostil_bucle.pdf", RESISTE, 1),
    "anidado": Caso("hostil_anidado.pdf", RESISTE, 1),
}

# PDF normales con bytes alterados, como los que explotan fallos de los lectores.
MUTADOS = 8
CASOS |= {f"mutado{n}": Caso(f"hostil_mutado_{n}.pdf", RESISTE, 6) for n in range(1, MUTADOS + 1)}

# Franjas de enlaces.pdf, de arriba abajo. Solo las dos primeras pueden ofrecerse, y siempre con aviso.
DESTINOS = ("https://example.com/seguro", "http://example.com/sin-cifrar", "intent://x#Intent;scheme=tel;end",
            "file:///sdcard/Download/", "content://settings/system", "javascript:alert(1)", "launch", "js")
