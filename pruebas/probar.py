"""Prueba el lector en un emulador (o en un teléfono, con permiso expreso) mediante adb.

    python probar.py --serie emulator-5554 --grupo 1
    python probar.py --serie emulator-5554 --casos abrir:clave,rotacion
    python probar.py --serie emulator-5554 --casos blanco:largo --repeticiones 10
    python probar.py --listar
"""
import argparse
import io
import os
import re
import shlex
import struct
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from urllib.parse import quote

from PIL import Image

from casos import ABRE, CARPETA, CASOS, CLAVE, CLAVE_PEDIDA, DESTINOS, MUTADOS, RESISTE
from tira import leer

RAIZ = Path(__file__).resolve().parent.parent
SALIDA = Path(__file__).resolve().parent / "salida"
APK = RAIZ / "app/build/outputs/apk/debug/app-debug.apk"
APK_ENSAYO = RAIZ / "app/build/outputs/apk/ensayo/app-ensayo.apk"
APK_PROVEEDOR = RAIZ / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
PAQUETE = "com.lectordocumentos.app.pruebas"
CLASES = "com.lectordocumentos.app"
INICIO = f"{PAQUETE}/{CLASES}.inicio.MainActivity"
ABRIR = f"{PAQUETE}/{CLASES}.inicio.AbrirActivity"
LECTOR = f"{CLASES}.pdf.PdfActivity"
PROVEEDOR = f"{PAQUETE}.test"
REMOTA = "/storage/emulated/0/Download/LectorPruebas"
TEMPORAL = "/data/local/tmp/lector_prueba.pdf"
VOLCADO = "/data/local/tmp/lector_ui.xml"

# Ajustar si cambia la redacción de los errores en la app.
TEXTO_ERROR = re.compile(
    r"no se (ha podido|han podido|pudo|puede)|no es un|dañad|corrupt|incomplet|vac[ií]o|no válido|error", re.I)
TEXTO_CIERRE_ANDROID = re.compile(r"(sigue fallando|se ha detenido|no responde|keeps stopping|isn't responding)", re.I)

GRUPOS = {
    "1": ["asociacion", "abrir:una", "abrir:xref", "abrir:basura", "abrir:nombre", "abrir:nombre_largo"],
    "2": ["abrir:clave", "abrir:clave128", "abrir:propietario", "abrir:truncado", "abrir:vacio", "abrir:texto"],
    "3": ["abrir:mixto", "abrir:enorme", "abrir:escaneado", "abrir:formulario", "abrir:alfabetos"],
    "4": ["abrir:largo", "abrir:grande", "rotacion"],
    "5": ["pagina", "recientes"],
    "6": ["proceso", "actualizar"],
    "7": ["primera_blanca", "blanco:una", "blanco:largo", "blanco:escaneado"],
    "8": ["blanco:mixto", "blanco:enorme", "blanco:grande"],
    "9": ["blanco_guardada:largo", "blanco_guardada:escaneado"],
    "11": ["recorrido:escaneado", "recorrido:grande"],
    "12": ["recorrido:largo", "recorrido:formulario", "recorrido:xref"],
    "13": ["bloque:largo", "bloque:grande", "bloque:escaneado"],
    "14": ["bloque:mixto", "bloque:clave", "bloque:xref"],
    "10": ["inerte", "enlaces", "abrir:bomba", "abrir:bucle", "abrir:anidado"],
    "15": ["inicio_hostil", *(f"abrir:mutado{n}" for n in range(1, MUTADOS + 1))],
}

MAXIMO_HUECO = 0.42

# Lo que muestra un fotograma del lector.
PAGINA, VACIO, OTRO = "página", "vacío", "otro"


class Fallo(Exception):
    pass


def zona_plana(imagen, arriba=0.13, abajo=0.90):
    """True si no hay nada dibujado entre las barras.

    Mira el 60 % central del ancho y exige que cada fila sea de un solo color. Así una
    página vacía cuenta como tal en tema claro u oscuro y aunque se vea la separación
    entre páginas, que solo cambia el color entre una fila y otra.
    """
    ancho, alto = imagen.size
    zona = imagen.convert("RGB").crop((ancho // 5, int(alto * arriba), ancho * 4 // 5, int(alto * abajo)))
    for y in range(0, zona.height, 3):
        fila = zona.crop((0, y, zona.width, y + 1))
        if any(maximo - minimo > 12 for minimo, maximo in fila.getextrema()):
            return False
    return True


def hueco_mayor(imagen, arriba=0.13, abajo=0.90):
    """Altura de la mayor franja seguida sin nada dibujado, en proporción al ancho.

    En los PDF de prueba hay algo dibujado cada 0,19 anchos, así que más de MAXIMO_HUECO
    es una página, o un trozo de ella, sin cargar.
    """
    ancho, alto = imagen.size
    zona = imagen.convert("RGB").crop((ancho // 10, int(alto * arriba), ancho * 9 // 10, int(alto * abajo)))
    mayor = actual = 0
    for y in range(0, zona.height, 4):
        fila = zona.crop((0, y, zona.width, y + 1))
        plana = all(maximo - minimo <= 12 for minimo, maximo in fila.getextrema())
        actual = actual + 4 if plana else 0
        mayor = max(mayor, actual)
    return mayor / ancho


def visibles(imagen):
    """Páginas en pantalla, sin la zona de las barras: el contador flotante tapa parte de la tira."""
    return leer(imagen.crop((0, int(imagen.height * 0.12), imagen.width, int(imagen.height * 0.92))))


def clasificar(imagen):
    if visibles(imagen):
        return PAGINA
    return VACIO if zona_plana(imagen) else OTRO  # OTRO: indicador de carga, mensaje, vista borrosa...


def juzgar(secuencia, tolerancia):
    """Busca un momento en blanco en [(ms, clase), ...]. Devuelve el motivo o None.

    Vacío justo después de la carga o después de verse la página: siempre es fallo.
    Vacío al principio (transición de entrada): se admite hasta `tolerancia` ms.
    """
    visto_otro = visto_pagina = False
    desde = None
    for ms, clase in secuencia:
        if clase == VACIO:
            if visto_pagina:
                return f"la página se vio y luego quedó en blanco (a los {ms} ms)"
            if visto_otro:
                return f"terminó la carga y la página estaba en blanco (a los {ms} ms)"
            desde = ms if desde is None else desde
            if ms - desde > tolerancia:
                return f"en blanco durante al menos {ms - desde} ms sin indicar que carga"
        else:
            desde = None
            visto_otro |= clase == OTRO
            visto_pagina |= clase == PAGINA
    return None if visto_pagina else "no llegó a verse ninguna página"


class Adb:
    def __init__(self, ruta, serie):
        self.base = [ruta, "-s", serie]

    def __call__(self, *partes, plazo=60, binario=False, comprobar=True):
        try:
            r = subprocess.run([*self.base, *map(str, partes)], capture_output=True, timeout=plazo,
                               stdin=subprocess.DEVNULL)
        except subprocess.TimeoutExpired:
            raise Fallo(f"adb {partes[0]} no respondió en {plazo} s") from None
        except OSError as e:
            raise Fallo(f"no se encuentra adb ({e.strerror}); define ANDROID_HOME o usa --adb") from None
        if comprobar and r.returncode:
            raise Fallo(f"adb {partes[0]}: {(r.stderr or r.stdout).decode('utf-8', 'replace').strip()[-300:]}")
        return r.stdout if binario else r.stdout.decode("utf-8", "replace")

    def sh(self, *partes, **k):
        """Cada parte llega intacta al programa del dispositivo (espacios, tildes, emoji)."""
        return self("shell", shlex.join(map(str, partes)), **k)


def esperar(condicion, plazo, pausa=0.5):
    fin = time.monotonic() + plazo
    while True:
        valor = condicion()
        if valor or time.monotonic() > fin:
            return valor
        time.sleep(pausa)


def centro(nodo):
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", nodo["bounds"]))
    return (x1 + x2) // 2, (y1 + y2) // 2


class Pruebas:
    def __init__(self, adb, fuente, repeticiones=3, tolerancia=500):
        self.adb, self.fuente, self.repeticiones, self.tolerancia = adb, fuente, repeticiones, tolerancia
        self.caso, self.capturas, self.uris = "", 0, {}

    # --- Estado del dispositivo ---

    def pid(self):
        return self.adb.sh("pidof", PAQUETE, comprobar=False).strip()

    @staticmethod
    def _actividad(texto):
        m = re.search(r"topResumedActivity=ActivityRecord\{\S+ \S+ ([^/\s]+)/([^\s}]+)", texto)
        if not m or m[1] != PAQUETE:
            return ""
        return m[1] + m[2] if m[2].startswith(".") else m[2]

    def actividad(self):
        """Clase de nuestra actividad en primer plano, o '' si manda otra app."""
        return self._actividad(self.adb.sh("dumpsys", "activity", "activities"))

    def nodos(self):
        """Nodos de la ventana activa. uiautomator falla si la pantalla se está moviendo."""
        for _ in range(3):
            self.adb.sh("rm", "-f", VOLCADO)
            self.adb.sh("uiautomator", "dump", VOLCADO, comprobar=False, plazo=40)
            xml = self.adb.sh("cat", VOLCADO, comprobar=False)
            if "<hierarchy" in xml:
                return [n.attrib for n in ET.fromstring(xml[xml.index("<"):]).iter("node")]
            time.sleep(1)
        return []

    @staticmethod
    def textos(nodos):
        return [t for n in nodos for t in (n.get("text"), n.get("content-desc")) if t]

    def guardar(self, imagen, nombre=""):
        self.capturas += 1
        archivo = f"{self.caso.replace(':', '-')}_{self.capturas}{'_' + nombre if nombre else ''}.png"
        imagen.save(SALIDA / archivo)
        return imagen

    def pantalla(self):
        imagen = Image.open(io.BytesIO(self.adb("exec-out", "screencap", "-p", binario=True)))
        imagen.load()
        return imagen

    def captura(self, nombre=""):
        return self.guardar(self.pantalla(), nombre)

    def fotograma(self):
        """(actividad, imagen) en una sola orden y sin comprimir: lo más rápido que da adb."""
        datos = self.adb("exec-out", "echo \"$(dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity)\"; screencap",
                         binario=True)
        linea, _, crudo = datos.partition(b"\n")
        ancho, alto, formato = struct.unpack("<III", crudo[:12])
        tamano = ancho * alto * 4
        if formato != 1 or len(crudo) < tamano:  # no es RGBA de 8 bits
            imagen = self.pantalla()
        else:
            imagen = Image.frombytes("RGBA", (ancho, alto), crudo[-tamano:]).convert("RGB")
        return self._actividad(linea.decode("utf-8", "replace")), imagen

    def paginas(self, plazo=20):
        """Páginas visibles según la tira de color; [] si no llega a verse ninguna."""
        return esperar(lambda: visibles(self.pantalla()), plazo)

    def revisar_registro(self, desde):
        texto = self.adb("logcat", "-d", "-b", "main,system,crash", "-v", "threadtime", "-T", desde)
        p = re.escape(PAQUETE)
        for patron, nombre in ((rf"FATAL EXCEPTION[^\n]*\n[^\n]*Process: {p}[, ]", "cierre inesperado"),
                               (rf"ANR in {p}\b(?!\.)", "ANR"), (rf">>> {p} <<<", "fallo nativo")):
            if m := re.search(patron, texto):
                ruta = SALIDA / f"{self.caso.replace(':', '-')}_logcat.txt"
                ruta.write_text(texto[max(0, m.start() - 2000):m.start() + 12000], encoding="utf-8")
                raise Fallo(f"{nombre}; ver salida/{ruta.name}")

    # --- Archivos ---

    def uri(self, clave):
        if clave not in self.uris:
            self.uris[clave] = (self._mediastore if self.fuente == "mediastore" else self._proveedor)(clave)
        return self.uris[clave]

    def _local(self, clave):
        ruta = CARPETA / CASOS[clave].archivo
        if not ruta.exists():
            raise Fallo(f"falta {ruta.name}: ejecuta generar_pdfs.py")
        return ruta

    def _proveedor(self, clave):
        ruta = self._local(clave)
        self.adb("push", ruta, TEMPORAL, plazo=300)
        uri = f"content://{PROVEEDOR}.pdfs/{quote(ruta.name)}"
        # `content` puede acabar con código 0 aunque falle: se mira también lo que escribe.
        error = self.adb("shell", f"content write --uri {shlex.quote(uri)} < {TEMPORAL} 2>&1; rm -f {TEMPORAL}",
                         plazo=300)
        if "rror" in error or "xception" in error:
            raise Fallo(f"el proveedor de pruebas no aceptó el archivo: {error.strip()[-300:]}")
        return uri

    def _mediastore(self, clave):
        ruta = self._local(clave)
        destino = f"{REMOTA}/{ruta.name}"
        self.adb.sh("mkdir", "-p", REMOTA)
        if self.adb.sh("stat", "-c", "%s", destino, comprobar=False).strip() != str(ruta.stat().st_size):
            self.adb("push", ruta, destino, plazo=300)
        self.adb.sh("content", "call", "--uri", "content://media", "--method", "scan_file", "--arg", destino,
                    comprobar=False)
        filtro = "_data='" + destino.replace("'", "''") + "'"

        def buscar():
            r = self.adb.sh("content", "query", "--uri", "content://media/external/file",
                            "--projection", "_id", "--where", filtro, comprobar=False)
            return re.search(r"_id=(\d+)", r)
        m = esperar(buscar, 10)
        if not m:
            raise Fallo(f"MediaStore no indexó {ruta.name}; prueba con --fuente proveedor")
        return f"content://media/external/file/{m[1]}"

    # --- Acciones ---

    def abrir(self, clave, esperar_lanzamiento=True):
        r = self.adb.sh("am", "start", *(["-W"] if esperar_lanzamiento else []),
                        "-a", "android.intent.action.VIEW", "-d", self.uri(clave), "-t", "application/pdf",
                        "--grant-read-uri-permission", "-n", ABRIR, comprobar=False)
        if re.search(r"SecurityException|Permission Denial", r):
            raise Fallo("Android no dejó ceder el permiso de lectura desde adb "
                        f"(no es un fallo de la app; prueba con --fuente proveedor): {r.strip()[-300:]}")
        if "Error" in r or "Exception" in r:
            raise Fallo(f"no se pudo lanzar: {r.strip()[-300:]}")

    def cerrar(self):
        self.adb.sh("am", "force-stop", PAQUETE)

    def tecla(self, nombre):
        self.adb.sh("input", "keyevent", nombre)

    def iniciar(self):
        self.adb.sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
                    "-n", INICIO)

    def exigir_lector(self, plazo=30):
        if not esperar(lambda: self.actividad() == LECTOR, plazo):
            self.captura("sin_lector")
            raise Fallo(f"no se abrió el lector. En primer plano: {self.actividad() or 'otra app'}; "
                        f"textos: {self.textos(self.nodos())[:12]}")

    def exigir_abierto(self, clave, plazo=30):
        self.exigir_lector(plazo)
        time.sleep(1)  # que termine la transición: las miniaturas del inicio también llevan tira
        paginas = self.paginas()
        self.captura()
        if not paginas:
            raise Fallo(f"el lector está abierto pero no se ve ninguna página; textos: {self.textos(self.nodos())[:12]}")
        if paginas[-1] > CASOS[clave].paginas:
            raise Fallo(f"páginas imposibles en pantalla: {paginas}")
        return paginas

    def en_recientes(self, clave):
        """Nodo del documento en la pantalla de inicio. El nombre puede salir recortado o sin extensión."""
        inicio = Path(CASOS[clave].archivo).stem[:20]
        for _ in range(3):
            for n in self.nodos():
                if n.get("package") == PAQUETE and any(inicio in (n.get(k) or "") for k in ("text", "content-desc")):
                    return n
            time.sleep(1)
        return None

    def localizar_reciente(self, clave):
        self.iniciar()
        nodo = self.en_recientes(clave)
        if not nodo:
            self.captura("sin_reciente")
            raise Fallo(f"{CASOS[clave].archivo} no está en la lista de recientes; "
                        f"textos: {self.textos(self.nodos())[:12]}")
        return centro(nodo)

    def abrir_desde_inicio(self, clave):
        self.adb.sh("input", "tap", *self.localizar_reciente(clave))
        return self.exigir_abierto(clave)

    def deslizar(self, tamano):
        ancho, alto = tamano
        self.adb.sh("input", "swipe", ancho // 2, alto * 3 // 4, ancho // 2, alto // 4, 200)

    def avanzar(self, veces=6):
        tamano = self.captura("antes").size
        for _ in range(veces):
            self.deslizar(tamano)
            time.sleep(0.4)
        time.sleep(2)  # fin de la inercia y guardado de la página
        paginas = self.paginas()
        self.captura("despues")
        if not paginas or paginas[0] < 3:
            raise Fallo(f"el desplazamiento no avanzó: se ven {paginas}")
        return paginas

    @staticmethod
    def misma_pagina(antes, despues, situacion):
        # Se admite una página de diferencia: el lector puede volver al principio de la guardada.
        if min(abs(a - d) for a in antes for d in despues) > 1:
            raise Fallo(f"{situacion}: se veía {antes} y ahora {despues}")
        return f"páginas {antes} -> {despues}"

    def vigilar_apertura(self, vuelta):
        """Captura sin parar desde el toque hasta ver la página, y otra vez algo después."""
        inicio = time.monotonic()
        secuencia, imagenes = [], []
        while time.monotonic() - inicio < 30:
            ms = int((time.monotonic() - inicio) * 1000)
            actividad, imagen = self.fotograma()
            if actividad != LECTOR:
                continue
            clase = clasificar(imagen)
            secuencia.append((ms, clase))
            if clase == VACIO and len(imagenes) < 3:
                imagenes.append((f"v{vuelta}_{ms}ms_vacio", imagen))
            if clase == PAGINA:
                imagenes.append((f"v{vuelta}_{ms}ms_pagina", imagen))
                break
        time.sleep(1.5)
        actividad, imagen = self.fotograma()
        if actividad == LECTOR:
            secuencia.append((int((time.monotonic() - inicio) * 1000), clasificar(imagen)))
        imagenes.append((f"v{vuelta}_despues", imagen))
        for nombre, img in imagenes:
            self.guardar(img, nombre)
        motivo = juzgar(secuencia, self.tolerancia)
        if not motivo and secuencia[-1][1] != PAGINA:
            motivo = "la página se vio y después dejó de verse"
        if motivo:
            raise Fallo(f"apertura {vuelta}: {motivo}. Secuencia: {secuencia}")
        return next(ms for ms, clase in secuencia if clase == PAGINA), leer(imagen)

    # --- Casos ---

    def caso_abrir(self, clave):
        caso = CASOS[clave]
        self.abrir(clave)
        if caso.esperado == ABRE:
            return f"se ven las páginas {self.exigir_abierto(clave)}"
        if caso.esperado == CLAVE_PEDIDA:
            return self._con_clave(clave)
        if caso.esperado == RESISTE and self.paginas(plazo=1):
            return "se abre"
        encontrado = []

        def hay_error():
            encontrado[:] = [t for t in self.textos(self.nodos()) if TEXTO_ERROR.search(t)]
            return encontrado
        esperar(hay_error, 20)
        self.captura()
        if caso.esperado == RESISTE and self.actividad() == LECTOR and not encontrado:
            # Sin tira de color no se sabe si dibujó algo; basta con que siga respondiendo.
            return f"no se cierra; textos: {self.textos(self.nodos())[:6]}"
        if any(TEXTO_CIERRE_ANDROID.search(t) for t in encontrado):
            raise Fallo(f"Android avisa de un cierre: {encontrado}")
        if not self.actividad():
            raise Fallo("la app no está en primer plano para mostrar el error")
        if not encontrado:
            raise Fallo(f"sin mensaje de error reconocible; textos: {self.textos(self.nodos())[:12]}")
        return f"mensaje: {encontrado[0]!r}"

    def _en_calma(self, situacion):
        """Nada ha salido de la app ni se ha mostrado un aviso del guion."""
        if self.actividad() != LECTOR:
            raise Fallo(f"{situacion}: se ha salido del lector a {self.actividad() or 'otra app'}")
        if any("EJECUTADO" in t.upper() for t in self.textos(self.nodos())):
            raise Fallo(f"{situacion}: se ha ejecutado el código del PDF")

    def caso_inerte(self):
        """Ni guiones, ni programas, ni envíos, ni enlaces automáticos."""
        self.abrir("activo")
        self.exigir_abierto("activo")
        for momento in ("al abrir", "al pasar de página"):
            time.sleep(3)
            self._en_calma(momento)
            self.deslizar(self.pantalla().size)
        self._en_calma("al final")
        return "no se ejecuta nada"

    def caso_enlaces(self):
        """Los enlaces web piden confirmación con la dirección; los demás no hacen nada."""
        self.abrir("enlaces")
        self.exigir_abierto("enlaces")
        time.sleep(1)
        imagen = self.captura("antes")
        ancho = imagen.width
        borde = imagen.convert("RGB").crop((8, 0, 9, imagen.height)).tobytes()
        blancas = [y for y in range(imagen.height) if borde[y * 3:y * 3 + 3] == b"\xff\xff\xff"]
        arriba, alto_pagina = blancas[0], ancho * 842 / 595
        vistos = []
        for i, destino in enumerate(DESTINOS):
            y = arriba + alto_pagina * (i + 0.5) / len(DESTINOS)
            self.adb.sh("input", "tap", str(ancho // 2), str(int(y)))
            time.sleep(1.5)
            self._en_calma(destino)
            textos = self.textos(self.nodos())
            self.captura(f"enlace{i}")
            # Los enlaces de la página también salen en el árbol de accesibilidad: cuenta el diálogo.
            ofrecido = "Abrir" in textos and any(destino in t for t in textos)
            if ofrecido != destino.startswith("http"):
                raise Fallo(f"{destino}: {'se ofrece abrirlo' if ofrecido else 'no se pide confirmación'}; {textos[:8]}")
            vistos.append(ofrecido)
            if ofrecido:
                self.tecla("KEYCODE_BACK")
                time.sleep(0.7)
        return f"{sum(vistos)} con confirmación, {len(vistos) - sum(vistos)} bloqueados"

    def _campo_clave(self):
        return next((n for n in self.nodos() if n.get("password") == "true"), None)

    def _escribir_clave(self, clave):
        campo = esperar(self._campo_clave, 20)
        if not campo:
            self.captura("sin_campo")
            raise Fallo(f"no pide la contraseña; textos: {self.textos(self.nodos())[:12]}")
        self.adb.sh("input", "tap", *centro(campo))
        self.tecla("KEYCODE_MOVE_END")
        self.adb.sh("input", "keyevent", *["KEYCODE_DEL"] * 12)
        self.adb.sh("input", "text", clave)
        self.tecla("KEYCODE_ENTER")
        time.sleep(2)

    def _con_clave(self, clave):
        self._escribir_clave("incorrecta")
        self.captura("clave_mala")
        if self.paginas(plazo=1):
            raise Fallo("se abrió con una contraseña incorrecta")
        self._escribir_clave(CLAVE)
        return f"rechaza la mala, acepta la buena y muestra {self.exigir_abierto(clave)}"

    def caso_blanco(self, clave):
        """Aperturas en frío desde otra app: la página no puede verse en blanco en ningún momento."""
        self.uri(clave)
        tiempos = []
        for vuelta in range(1, self.repeticiones + 1):
            self.cerrar()
            self.abrir(clave, esperar_lanzamiento=False)
            tiempos.append(self.vigilar_apertura(vuelta)[0])
        return f"{len(tiempos)} aperturas sin blanco; página visible a los {tiempos} ms"

    def caso_blanco_guardada(self, clave):
        """Igual, pero desde recientes y en una página que no es la primera."""
        self.abrir(clave)
        self.exigir_abierto(clave)
        antes = self.avanzar()
        self.tecla("KEYCODE_BACK")
        time.sleep(1.5)
        tiempos = []
        for vuelta in range(1, self.repeticiones + 1):
            self.cerrar()
            punto = self.localizar_reciente(clave)
            self.adb.sh("input", "tap", *punto)
            ms, paginas = self.vigilar_apertura(vuelta)
            self.misma_pagina(antes, paginas, f"apertura {vuelta}: no vuelve a la página guardada")
            tiempos.append(ms)
        return f"{len(tiempos)} aperturas en {antes} sin blanco; página visible a los {tiempos} ms"

    def _completa(self, situacion, total, plazo=5.0):
        """Espera a que no falte nada en pantalla y devuelve (segundos, páginas visibles)."""
        inicio = time.monotonic()
        while True:
            antes = time.monotonic() - inicio
            imagen = self.pantalla()
            # El ruido del PDF grande puede parecer alguna vez una tira de otra página.
            paginas = [n for n in visibles(imagen) if n <= total]
            if paginas and hueco_mayor(imagen) <= MAXIMO_HUECO:
                return antes, paginas
            if antes > plazo:
                self.guardar(imagen, "incompleta")
                raise Fallo(f"{situacion}: falta parte de la página tras {plazo:.0f} s "
                            f"(hueco de {hueco_mayor(imagen):.2f} anchos; se leen {paginas})")

    def caso_recorrido(self, clave):
        """Primera apertura, con la app sin datos: todas las páginas deben cargar enteras."""
        self.adb.sh("pm", "clear", PAQUETE)
        self.abrir(clave)
        self.exigir_lector()
        total, vistas, esperas = CASOS[clave].paginas, set(), []
        espera, paginas = self._completa("al abrir", total, 20)
        vistas.update(paginas)
        ancho, alto = self.pantalla().size
        # Despacio: cada gesto avanza menos de una página.
        for _ in range(min(total * 2 + 2, 24)):
            self.adb.sh("input", "swipe", ancho // 2, alto * 3 // 4, ancho // 2, alto * 3 // 8, 350)
            espera, paginas = self._completa(f"despacio, tras {sorted(vistas)[-1]}", total)
            esperas.append(espera)
            vistas.update(paginas)
            if total in paginas:
                break
        faltan = sorted(set(range(1, max(vistas) + 1)) - vistas)
        if faltan:
            raise Fallo(f"páginas que no se han llegado a ver: {faltan}")
        # Deprisa, en los dos sentidos: al parar no puede quedar nada a medias.
        for vuelta, (de, a) in enumerate(((4, 1), (1, 4), (4, 1), (1, 4))):
            for _ in range(5):
                self.adb.sh("input", "swipe", ancho // 2, alto * de // 5, ancho // 2, alto * a // 5, 60)
            espera, paginas = self._completa(f"deprisa, vuelta {vuelta + 1}", total)
            esperas.append(espera)
        self.captura("fin")
        return (f"{len(vistas)} de {total} páginas vistas una a una, todas enteras; "
                f"espera media {sum(esperas) / len(esperas):.1f} s, máxima {max(esperas):.1f} s")

    def _tocar(self, texto, plazo=10):
        nodo = esperar(lambda: next((n for n in self.nodos() if texto in (n.get("text"), n.get("content-desc"))), None), plazo)
        if not nodo:
            self.captura("sin_boton")
            raise Fallo(f"no aparece «{texto}»; textos: {self.textos(self.nodos())[:12]}")
        self.adb.sh("input", "tap", *centro(nodo))

    def _celdas(self):
        """Páginas de la vista en bloque que están enteras en pantalla: {número: (x1, y1, x2, y2)}."""
        celdas = {}
        for n in self.nodos():
            if m := re.fullmatch(r"Página (\d+)", n.get("content-desc") or ""):
                x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", n["bounds"]))
                if y2 - y1 > (x2 - x1) * 1.4:
                    celdas[int(m[1])] = (x1, y1, x2, y2)
        return celdas

    def _celdas_dibujadas(self, situacion, plazo=15):
        """Espera a que todas las celdas a la vista tengan su miniatura."""
        celdas = self._celdas()
        if not celdas:
            self.captura("sin_celdas")
            raise Fallo(f"{situacion}: no se ve ninguna página; textos: {self.textos(self.nodos())[:12]}")

        def vacias():
            imagen = self.pantalla().convert("RGB")
            faltan = []
            for n, (x1, y1, x2, y2) in celdas.items():
                # Franja central, sin el borde ni el número.
                zona = imagen.crop((x1 + (x2 - x1) // 4, y1 + 12, x2 - (x2 - x1) // 4, y1 + (x2 - x1)))
                if all(b - a <= 12 for a, b in zona.getextrema()):
                    faltan.append(n)
            return faltan
        if not esperar(lambda: not vacias(), plazo):
            self.captura("sin_dibujar")
            raise Fallo(f"{situacion}: páginas sin dibujar tras {plazo} s: {vacias()}")
        return celdas

    def caso_bloque(self, clave):
        """Vista en bloque: miniaturas dibujadas, tirador, salto a la página tocada y volver sin moverse."""
        caso = CASOS[clave]
        self.abrir(clave)
        if caso.esperado == CLAVE_PEDIDA:
            self._con_clave(clave)
        antes = self.exigir_abierto(clave)
        self._tocar("Ver todas las páginas")
        time.sleep(1)
        celdas = self._celdas_dibujadas("al abrir")
        self.captura("bloque")
        self.tecla("KEYCODE_BACK")
        time.sleep(1)
        self.misma_pagina(antes, self.paginas(), "al cerrar la vista en bloque")
        self._tocar("Ver todas las páginas")
        time.sleep(1)
        if caso.paginas > 60:
            ancho, alto = self.pantalla().size
            self.adb.sh("input", "swipe", ancho - 20, int(alto * 0.15), ancho - 20, int(alto * 0.7), 1500)
            time.sleep(1)
            celdas = self._celdas_dibujadas("tras el tirador")
            self.captura("tirador")
            if min(celdas) < caso.paginas // 3:
                raise Fallo(f"el tirador no avanza: se ven {sorted(celdas)}")
        destino = max(celdas)
        x1, y1, x2, y2 = celdas[destino]
        self.adb.sh("input", "tap", (x1 + x2) // 2, (y1 + y2) // 2)
        inicio = time.monotonic()
        # En cuanto se va la cuadrícula, la página tiene que estar ya entera.
        while time.monotonic() - inicio < 8:
            imagen = self.pantalla()
            if destino in visibles(imagen):
                self.guardar(imagen, "salto")
                return f"{len(celdas)} miniaturas dibujadas; salta a la página {destino}"
            if zona_plana(imagen):
                self.guardar(imagen, "salto_blanco")
                raise Fallo("al saltar se ve la página en blanco")
        self.captura("sin_salto")
        raise Fallo(f"no salta a la página {destino}; se ven {visibles(self.pantalla())}")

    def caso_inicio_hostil(self):
        """Las miniaturas del inicio también se dibujan aisladas: un PDF hostil no puede cerrar la app."""
        self.adb.sh("pm", "clear", PAQUETE)
        hostiles = ("bomba", "bucle", "anidado")
        for clave in hostiles:
            self.abrir(clave)
            self.exigir_lector()
            time.sleep(2)
            self.cerrar()
        self.abrir("una")
        self.exigir_abierto("una")
        self.cerrar()
        self.iniciar()
        pid = self.pid()
        if faltan := [c for c in (*hostiles, "una") if not self.en_recientes(c)]:
            raise Fallo(f"faltan en el inicio: {faltan}")
        _, y = centro(self.en_recientes("una"))

        def miniatura():
            # La tira de color de los PDF de prueba empieza en magenta.
            imagen = self.pantalla().convert("RGB")
            zona = imagen.crop((0, max(0, y - 120), imagen.width // 5, y + 120)).tobytes()
            return any(zona[i] > 200 and zona[i + 1] < 90 and zona[i + 2] > 200 for i in range(0, len(zona), 3))
        # De una en una y con un límite de tiempo cada una: la del documento normal puede ser la última.
        dibujada = esperar(miniatura, 70, 2)
        time.sleep(10)
        self.captura("inicio")
        if not pid or self.pid() != pid:
            raise Fallo("la app se ha reiniciado al dibujar las miniaturas")
        if not dibujada:
            raise Fallo("el documento normal se ha quedado sin miniatura")
        return "el inicio aguanta con tres PDF hostiles en la lista"

    def caso_primera_blanca(self):
        """La página 1 está vacía de verdad: debe abrirse igual, sin quedarse cargando."""
        self.abrir("primera_blanca")
        self.exigir_lector()
        if not esperar(lambda: zona_plana(self.pantalla(), abajo=0.5), 10):
            self.captura("cargando")
            raise Fallo(f"sigue cargando o muestra un aviso; textos: {self.textos(self.nodos())[:12]}")
        tamano = self.captura().size
        paginas = self.paginas(plazo=3)
        if not paginas:
            self.deslizar(tamano)
            paginas = self.paginas(plazo=8)
            self.captura("tras_deslizar")
        if not paginas:
            raise Fallo("tras la primera página vacía no se llega a ver la segunda")
        return f"se abre y se ven las páginas {paginas}"

    def caso_asociacion(self):
        r = self.adb.sh("cmd", "package", "query-activities", "--brief", "-a", "android.intent.action.VIEW",
                        "-c", "android.intent.category.DEFAULT", "-t", "application/pdf", "-d", "content://ejemplo/1")
        if not re.search(rf"{re.escape(PAQUETE)}/\S*AbrirActivity", r):
            raise Fallo(f"Android no ofrece la app para abrir PDF: {r.strip()[-300:]}")
        return "Android ofrece la app para abrir PDF"

    def caso_pagina(self):
        self.abrir("largo")
        self.exigir_abierto("largo")
        antes = self.avanzar()
        self.tecla("KEYCODE_BACK")
        time.sleep(1.5)
        self.cerrar()
        return self.misma_pagina(antes, self.abrir_desde_inicio("largo"), "al reabrir no recuerda la página")

    def caso_rotacion(self):
        ajustes = {a: self.adb.sh("settings", "get", "system", a).strip()
                   for a in ("accelerometer_rotation", "user_rotation")}

        def girar(valor):
            self.adb.sh("settings", "put", "system", "accelerometer_rotation", 0)
            self.adb.sh("settings", "put", "system", "user_rotation", valor)
            time.sleep(3)
        try:
            girar(0)
            self.abrir("largo")
            self.exigir_abierto("largo")
            antes = self.avanzar()
            pid = self.pid()
            girar(1)
            horizontal = self.paginas()
            imagen = self.captura("horizontal")
            if imagen.width <= imagen.height:
                raise Fallo("la pantalla no giró")
            if not horizontal:
                raise Fallo("en horizontal no se ve ninguna página")
            self.misma_pagina(antes, horizontal, "al girar cambia de página")
            girar(0)
            vuelta = self.paginas()
            self.captura("vertical")
            if not vuelta:
                raise Fallo("al volver a vertical no se ve ninguna página")
            if self.pid() != pid:
                raise Fallo("el proceso se reinició al girar")
            return self.misma_pagina(antes, vuelta, "al volver a vertical cambia de página")
        finally:
            for a, v in ajustes.items():
                if v == "null":
                    self.adb.sh("settings", "delete", "system", a)
                else:
                    self.adb.sh("settings", "put", "system", a, v)

    def caso_recientes(self):
        for clave in ("una", "nombre"):
            self.abrir(clave)
            self.exigir_abierto(clave)
            self.cerrar()
        self.iniciar()
        nodos = {clave: self.en_recientes(clave) for clave in ("una", "nombre")}
        self.captura("lista")
        if faltan := [k for k, n in nodos.items() if not n]:
            raise Fallo(f"faltan en recientes: {faltan}; textos: {self.textos(self.nodos())[:12]}")
        if centro(nodos["nombre"])[1] >= centro(nodos["una"])[1]:
            raise Fallo("el último documento abierto no sale primero")
        self.abrir_desde_inicio("nombre")
        return "los dos documentos en orden, y se abre al tocarlo"

    def caso_proceso(self):
        self.abrir("largo")
        self.exigir_abierto("largo")
        self.cerrar()
        # Desde el inicio, para que la tarea sea la misma que recupera el icono de la app.
        self.abrir_desde_inicio("largo")
        antes = self.avanzar()
        self.tecla("KEYCODE_HOME")
        time.sleep(3)
        pid = self.pid()
        self.adb.sh("am", "kill", PAQUETE)
        if not esperar(lambda: self.pid() != pid, 5):
            self.adb.sh("run-as", PAQUETE, "kill", "-9", *pid.split())
            if not esperar(lambda: self.pid() != pid, 5):
                raise Fallo("no se pudo matar el proceso")
        self.iniciar()
        despues = self.exigir_abierto("largo")
        return self.misma_pagina(antes, despues, "tras matar el proceso no vuelve a la página")

    def caso_actualizar(self):
        self.abrir("una")
        self.exigir_abierto("una")
        self.cerrar()
        self.adb("install", "-r", APK, plazo=180)
        self.abrir_desde_inicio("una")
        return "se conservan los recientes y el documento se abre"

    def ejecutar(self, nombre):
        self.caso, self.capturas = nombre, 0
        for vieja in SALIDA.glob(f"{nombre.replace(':', '-')}_*"):
            vieja.unlink()
        self.cerrar()
        desde = self.adb.sh("date", "+%m-%d %H:%M:%S.000").strip()
        tipo, _, clave = nombre.partition(":")
        try:
            detalle = getattr(self, f"caso_{tipo}")(*([clave] if clave else []))
            if tipo != "asociacion" and not self.pid():
                raise Fallo("el proceso de la app ha muerto")
        except Fallo:
            # Un cierre de la app explica mejor el fallo que su consecuencia.
            self.revisar_registro(desde)
            raise
        self.revisar_registro(desde)
        return detalle


def es_emulador(adb):
    return any(adb.sh("getprop", p, comprobar=False).strip() == "1" for p in ("ro.kernel.qemu", "ro.boot.qemu"))


def buscar_adb():
    """ANDROID_HOME, luego sdk.dir de local.properties, luego el PATH."""
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    propiedades = RAIZ / "local.properties"
    if not sdk and propiedades.exists():
        if m := re.search(r"^sdk\.dir\s*=\s*(.+)$", propiedades.read_text(encoding="utf-8"), re.M):
            sdk = re.sub(r"\\(.)", r"\1", m[1].strip())
    if sdk:
        ruta = Path(sdk) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
        if ruta.exists():
            return str(ruta)
    return "adb"


def positivo(texto):
    if int(texto) < 1:
        raise ValueError
    return int(texto)


def main():
    sys.stdout.reconfigure(encoding="utf-8", line_buffering=True)
    todos = [c for g in GRUPOS.values() for c in g]
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--serie", help="número de serie de adb")
    p.add_argument("--grupo", choices=GRUPOS, action="append", help="se puede repetir")
    p.add_argument("--casos", help="nombres separados por comas; blanco: y blanco_guardada: valen con cualquier PDF que abra")
    p.add_argument("--listar", action="store_true")
    p.add_argument("--repeticiones", type=positivo, default=3, help="aperturas en frío de los casos blanco (3)")
    p.add_argument("--tolerancia", type=int, default=500,
                   help="ms vacíos admitidos al entrar, antes del indicador de carga (500)")
    p.add_argument("--fuente", choices=("mediastore", "proveedor"), default="mediastore",
                   help="de dónde sale el content:// (proveedor = app auxiliar de androidTest)")
    p.add_argument("--ensayo", action="store_true", help="usa la versión optimizada (gradlew assembleEnsayo)")
    p.add_argument("--sin-instalar", action="store_true")
    p.add_argument("--borrar-datos", action="store_true", help="vacía antes los datos de la app de pruebas")
    p.add_argument("--limpiar", action="store_true", help="quita del dispositivo los PDF y las apps de prueba")
    p.add_argument("--permitir-telefono", action="store_true")
    p.add_argument("--adb", default=buscar_adb())
    a = p.parse_args()
    global APK
    if a.ensayo:
        APK = APK_ENSAYO
    if a.listar:
        for g, casos in GRUPOS.items():
            print(f"grupo {g}: {', '.join(casos)}")
        return 0
    if not a.serie:
        p.error("falta --serie")
    elegidos = a.casos.split(",") if a.casos else [c for g in a.grupo or GRUPOS for c in GRUPOS[g]]
    validos = {*todos, *(f"{t}:{c}" for t in ("blanco", "blanco_guardada", "recorrido") for c in CASOS
                         if CASOS[c].esperado == ABRE and c != "primera_blanca")}
    if malos := [c for c in elegidos if c not in validos]:
        p.error(f"casos desconocidos: {', '.join(malos)}")

    adb = Adb(a.adb, a.serie)
    try:
        if adb("get-state").strip() != "device":
            raise Fallo("el dispositivo no está listo")
        if not a.permitir_telefono and not es_emulador(adb):
            raise Fallo("no es un emulador; para usar un teléfono añade --permitir-telefono")
        if a.limpiar:
            adb.sh("rm", "-rf", REMOTA)
            adb.sh("rm", "-f", TEMPORAL, VOLCADO)
            for paquete in (PROVEEDOR, PAQUETE):
                adb("uninstall", paquete, comprobar=False)
            print("Dispositivo limpio.")
            return 0
        SALIDA.mkdir(exist_ok=True)
        if not a.sin_instalar:
            for apk in (APK, APK_PROVEEDOR) if a.fuente == "proveedor" else (APK,):
                if not apk.exists():
                    raise Fallo(f"falta {apk.name}: compila con gradlew assembleDebug assembleDebugAndroidTest")
                adb("install", "-r", apk, plazo=180)
        if a.borrar_datos:
            adb.sh("pm", "clear", PAQUETE)
        adb.sh("input", "keyevent", "KEYCODE_WAKEUP")
        adb.sh("wm", "dismiss-keyguard", comprobar=False)
    except Fallo as e:
        print(f"No se puede empezar: {e}")
        return 2

    pruebas, fallos = Pruebas(adb, a.fuente, a.repeticiones, a.tolerancia), 0
    for nombre in elegidos:
        inicio = time.monotonic()
        try:
            estado, detalle = "BIEN ", pruebas.ejecutar(nombre)
        except Fallo as e:
            estado, detalle, fallos = "FALLO", e, fallos + 1
        print(f"{estado} {nombre:26} {time.monotonic() - inicio:5.1f} s  {detalle}")
    print(f"\n{len(elegidos) - fallos} bien, {fallos} con fallo. Capturas en pruebas/salida")
    return 1 if fallos else 0


if __name__ == "__main__":
    sys.exit(main())
