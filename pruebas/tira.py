"""Tira de color con el número de página, legible desde una captura de pantalla.

Permite saber qué página se ve realmente, sin depender de los textos del lector.
Celdas: marca magenta, negro, blanco, 10 bits, paridad, marca cian.
También se reconoce si el lector invierte los colores (modo oscuro).
"""
import re
from collections import Counter

BITS = 10
CELDAS = BITS + 5


def celdas(numero):
    bits = [(numero >> i) & 1 for i in reversed(range(BITS))]
    return ["M", 1, 0, *bits, sum(bits) % 2, "C"]


def dibujar(lienzo, ancho, alto, numero):
    """Dibuja la tira varias veces por página; todo es proporcional al ancho."""
    colores = {"M": (1, 0, 1), "C": (0, 1, 1), 1: (0, 0, 0), 0: (1, 1, 1)}
    celda, grosor, paso = ancho * 0.6 / CELDAS, ancho * 0.022, ancho * 0.19
    x0, y = ancho * 0.2, alto - ancho * 0.12
    primera = True
    while primera or y > ancho * 0.05:
        primera = False
        lienzo.setFillColorRGB(1, 1, 1)
        lienzo.rect(x0 - celda, y - grosor * 0.4, celda * (CELDAS + 2), grosor * 1.8, stroke=0, fill=1)
        for i, c in enumerate(celdas(numero)):
            lienzo.setFillColorRGB(*colores[c])
            lienzo.rect(x0 + i * celda, y, celda, grosor, stroke=0, fill=1)
        y -= paso
    lienzo.setFillColorRGB(0, 0, 0)


# Clase de cada píxel: bit 2 = rojo, bit 1 = verde, bit 0 = azul.
_MARCAS = re.compile(rb"(\x05{4,}|\x02{4,})")


def leer(imagen):
    """Números de página visibles en una imagen de Pillow, en orden."""
    from PIL import ImageChops

    canales = imagen.convert("RGB").split()
    clase = None
    for canal, peso in zip(canales, (4, 2, 1)):
        plano = canal.point(lambda v, p=peso: p if v >= 128 else 0)
        clase = plano if clase is None else ImageChops.add(clase, plano)
    ancho, alto = clase.size
    datos = clase.tobytes()
    votos = Counter()
    for y in range(0, alto, 2):
        fila = datos[y * ancho:(y + 1) * ancho]
        for m in _MARCAS.finditer(fila):
            inicio, w = m.start(), m.end() - m.start()
            if w < ancho * 0.012:  # una miniatura del inicio, no una página abierta
                continue
            final = b"\x03" if m.group()[0] == 5 else b"\x04"
            c = fila.find(final * max(3, w // 2), int(inicio + w * 11.5), int(inicio + w * 17))
            if c < 0:
                continue
            fin = c
            while fin < ancho and fila[fin] == final[0]:
                fin += 1
            w = (fin - inicio) / CELDAS
            v = [fila[min(ancho - 1, int(inicio + (i + 0.5) * w))] for i in range(1, CELDAS - 1)]
            if set(v) != {0, 7} or v[0] == v[1]:
                continue
            bits = [int(x == v[0]) for x in v[2:]]
            if sum(bits[:-1]) % 2 == bits[-1]:
                votos[int("".join(map(str, bits[:-1])), 2)] += 1
    return sorted(n for n, k in votos.items() if k >= 3 and n > 0)
