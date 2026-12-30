"""Impide publicar datos privados.

Revisa los archivos del repositorio, todo el historial de git, las notas y el APK.
Los datos personales que busca se leen del equipo al ejecutarse: aquí no hay ninguno.
Solo muestra dónde está el problema y qué regla lo detecta, nunca el dato.

  python herramientas/comprobar_privacidad.py [--apk app.apk] [--notas notas.txt]
  python herramientas/comprobar_privacidad.py --autoprueba
  python herramientas/comprobar_privacidad.py --sin-equipo   (en GitHub, donde no se conocen los datos personales)

Termina con 0 si todo está limpio, 1 si hay hallazgos y 2 si no se pudo comprobar.
"""
import argparse
import io
import os
import re
import socket
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

IDENTIDAD = b"Lector de Documentos <lector@example.invalid>"
CORREOS_ADMITIDOS = re.compile(rb"(?i)(@example\.\w+|@ejemplo\.com|^noreply@anthropic\.com)$")
CORREO = re.compile(rb"(?<![\w$.+%-])[\w.+%-]+@[\w-]+(?:\.[\w-]+)*\.[A-Za-z]{2,}")

ARCHIVOS_PROHIBIDOS = re.compile(
    r"(?i)(^|/)(firma\.properties|local\.properties|\.env[^/]*|\.netrc|id_(rsa|dsa|ecdsa|ed25519)"
    r"|version-control-info\.textproto|[^/]+\.(jks|keystore|bks|p12|pfx|pem|key|apk|aab))$"
)
REGLAS = {
    "clave privada": re.compile(rb"-----BEGIN [A-Z ]*PRIVATE KEY"),
    "token": re.compile(
        rb"(?<![A-Za-z0-9])(gh[pousr]_[A-Za-z0-9]{30,}|github_pat_\w{30,}|AIza[\w-]{35}|AKIA[0-9A-Z]{16}"
        rb"|xox[abprs]-[\w-]{10,}|sk-[\w-]{30,}|eyJ[\w-]{10,}\.eyJ[\w-]{10,}\.[\w-]{10,})"
    ),
    "ruta personal": re.compile(
        rb"(?i)([a-z]\\*:[\\/]+users[\\/]+\w|(?<![\w/.])/([a-z]/)?(users|home)/[a-z]\w*/)"
    ),
}
CONTRASENA = re.compile(
    rb"(?i)(password|passwd|contrase\xc3\xb1a|secret|api_?key|token)\w*[\"']?\s*[=:]\s*[\"'][^\"'$\s]{4,}[\"']"
)
CONTRASENA_PROPERTIES = re.compile(rb"(?im)^[ \t]*[\w.]*(password|clave|secret|token)[\w.]*[ \t]*=[ \t]*\S+")


class NoComprobable(Exception):
    pass


def ejecutar(raiz, *orden, entrada=None):
    try:
        r = subprocess.run(["git", "-C", str(raiz), *orden], input=entrada, capture_output=True)
    except OSError as e:
        raise NoComprobable("no se puede ejecutar git") from e
    if r.returncode:
        raise NoComprobable(f"ha fallado git {orden[0]}; ¿es esto un repositorio?")
    return r.stdout


def leer_propiedades(ruta):
    if not ruta.exists():
        return {}
    lineas = ruta.read_text("utf-8", "replace").splitlines()
    pares = (linea.split("=", 1) for linea in lineas if "=" in linea and not linea.lstrip().startswith("#"))
    return {clave.strip(): valor.strip() for clave, valor in pares}


def datos_del_equipo(raiz):
    """Pares (regla, texto) propios de este equipo."""
    casa = Path.home()
    datos = [("usuario", os.environ.get("USERNAME")), ("usuario", os.environ.get("USER")), ("usuario", casa.name)]
    datos += [("equipo", os.environ.get("COMPUTERNAME")), ("equipo", socket.gethostname())]
    for campo in ("name", "email"):
        r = subprocess.run(["git", "config", "--global", "--get", f"user.{campo}"], capture_output=True, cwd=casa)
        valor = r.stdout.decode("utf-8", "replace").strip()
        datos.append((f"git global ({campo})", valor))
        if campo == "name":
            datos += [("git global (name)", parte) for parte in valor.split() if len(parte) >= 4]
    sdk = re.sub(r"\\(.)", r"\1", leer_propiedades(raiz / "local.properties").get("sdk.dir", ""))
    carpetas = [str(casa), str(raiz), sdk, os.environ.get("ANDROID_HOME")]
    if raiz.parent != Path(raiz.anchor):
        carpetas.append(str(raiz.parent))
    datos += [("ruta de este equipo", carpeta) for carpeta in carpetas]
    datos.append(("contraseña de la firma", leer_propiedades(raiz / "firma.properties").get("clave")))
    return datos


def patron_literal(texto):
    # En dex y resources.arsc cada cadena va tras un NUL y uno o dos bytes de longitud, que pueden parecer letras.
    inicio = rb"(?:(?<![A-Za-z0-9])|(?<=\x00[A-Za-z0-9])|(?<=\x00[\s\S][A-Za-z0-9]))"
    variantes = []
    for variante in {texto, texto.lower(), texto.upper()}:
        partes = [re.escape(p.encode()) for p in re.split(r"[\\/]+", variante)]
        variantes.append(rb"[\\/]+".join(partes).replace(b":", rb"\\*:"))
    return re.compile(inicio + rb"(?i:" + b"|".join(variantes) + rb")(?![A-Za-z0-9])")


class Revision:
    def __init__(self, datos, publico=()):
        self.hallazgos = []
        self.publico = [p.encode() for p in publico if p]
        self.literales = {(regla, texto): patron_literal(texto) for regla, texto in datos if texto and len(texto) >= 3}

    def anotar(self, lugar, regla):
        limpio = lugar.encode("utf-8", "replace")
        for patron in [*self.literales.values(), *REGLAS.values()]:
            limpio = patron.sub(b"***", limpio)
        hallazgo = (limpio.decode("utf-8", "replace"), regla)
        if hallazgo not in self.hallazgos:
            self.hallazgos.append(hallazgo)

    def ruta(self, lugar, ruta):
        if ARCHIVOS_PROHIBIDOS.search(ruta):
            self.anotar(lugar, "archivo que no debe publicarse")
        self.buscar(f"{lugar} (nombre)", ruta.encode())

    def buscar(self, lugar, datos):
        for publico in self.publico:
            datos = datos.replace(publico, b" ")
        # Texto UTF-16 dentro de binarios (recursos de Android, metadatos de PDF).
        utf16 = [m[0][::2] for m in re.finditer(rb"(?:[\x20-\x7e]\x00){4,}", datos)]
        utf16 += [m[0][1::2] for m in re.finditer(rb"(?:\x00[\x20-\x7e]){4,}", datos)]
        for parte in (datos, b"\n".join(utf16)):
            for regla, patron in REGLAS.items():
                if patron.search(parte):
                    self.anotar(lugar, regla)
            for (regla, _), patron in self.literales.items():
                if patron.search(parte):
                    self.anotar(lugar, regla)

    def fuente(self, lugar, datos, propiedades=False):
        """Contenido propio: además de lo anterior, contraseñas y correos."""
        self.contenido(lugar, datos)
        if b"\x00" in datos:
            return
        if CONTRASENA.search(datos) or (propiedades and CONTRASENA_PROPERTIES.search(datos)):
            self.anotar(lugar, "contraseña escrita")
        if any(not CORREOS_ADMITIDOS.search(c) for c in CORREO.findall(datos)):
            self.anotar(lugar, "correo")

    def contenido(self, lugar, datos):
        self.buscar(lugar, datos)
        if datos[:4] == b"PK\x03\x04":
            self.comprimido(lugar, datos)

    def comprimido(self, lugar, datos):
        try:
            with zipfile.ZipFile(io.BytesIO(datos)) as z:
                for entrada in z.infolist():
                    self.ruta(f"{lugar}!{entrada.filename}", entrada.filename)
                    self.contenido(f"{lugar}!{entrada.filename}", z.read(entrada))
        except (zipfile.BadZipFile, RuntimeError, NotImplementedError) as e:
            raise NoComprobable(f"no se puede abrir un archivo comprimido: {type(e).__name__}") from e

    def archivos(self, raiz):
        # También los que aún no están en git pero entrarían con «git add».
        lista = ejecutar(raiz, "ls-files", "-z", "--cached", "--others", "--exclude-standard")
        for nombre in sorted({n.decode("utf-8", "replace") for n in lista.split(b"\0") if n}):
            self.ruta(nombre, nombre)
            if (raiz / nombre).is_file():
                self.fuente(nombre, (raiz / nombre).read_bytes(), nombre.endswith(".properties"))

    def historial(self, raiz):
        for ref in ejecutar(raiz, "for-each-ref", "--format=%(refname)").splitlines():
            self.buscar("nombre de rama o etiqueta", ref)
        nombres = ejecutar(raiz, "log", "--all", "-m", "--root", "--format=", "--name-only", "-z")
        for nombre in {n.decode("utf-8", "replace").strip("\n") for n in nombres.split(b"\0")} - {""}:
            self.ruta(f"historial: {nombre}", nombre)

        objetos = {}
        for linea in ejecutar(raiz, "rev-list", "--all", "--objects").splitlines():
            sha, _, nombre = linea.partition(b" ")
            objetos[sha] = nombre.decode("utf-8", "replace")
        flujo = io.BytesIO(ejecutar(raiz, "cat-file", "--batch", entrada=b"\n".join(objetos) + b"\n" if objetos else b""))
        while cabecera := flujo.readline().split():
            sha, tipo, tamano = cabecera
            datos = flujo.read(int(tamano))
            flujo.read(1)
            corto = sha[:10].decode()
            if tipo == b"blob":
                nombre = objetos[sha]
                self.fuente(f"historial {corto}: {nombre}", datos, nombre.endswith(".properties"))
            elif tipo in (b"commit", b"tag"):
                self.confirmacion(f"historial {corto} ({tipo.decode()})", datos)

    def confirmacion(self, lugar, datos):
        cabecera, _, mensaje = datos.partition(b"\n\n")
        for papel, persona in re.findall(rb"(?m)^(author|committer|tagger) (.*) \d+ [+-]\d{4}$", cabecera):
            if persona != IDENTIDAD:
                self.anotar(lugar, f"identidad no neutra ({papel.decode()})")
        if b"\ngpgsig" in cabecera or b"-----BEGIN PGP SIGNATURE" in mensaje:
            self.anotar(lugar, "firma personal")
        self.fuente(lugar, mensaje)

    def apk(self, ruta):
        # El archivo entero incluye el bloque de firma, donde va el certificado.
        self.contenido(ruta.name, ruta.read_bytes())


def repositorio_publico(raiz):
    gradle = raiz / "app" / "build.gradle.kts"
    m = re.search(r'"REPO_GITHUB",\s*"\\"([^"\\]+)\\""', gradle.read_text("utf-8")) if gradle.exists() else None
    return [m[1]] if m else []


def autoprueba():
    """Planta un dato de cada tipo y comprueba que se detecta. Las muestras se montan por partes."""
    datos = [("usuario", "fulanita"), ("equipo", "PC-DE-PRUEBA"), ("git global (name)", "Fulanita Pérez"),
             ("contraseña de la firma", "abrete-sesamo")]
    casa = "C:" + "\\Users\\" + "alguien\\cosas"
    token = "ghp" + "_" + "a1B2" * 9
    correo = "alguien" + "@" + "correo.es"
    muestras = {
        "clave.txt": ("-----BEGIN RSA " + "PRIVATE KEY-----", "clave privada"),
        "token.txt": (token, "token"),
        "ruta.txt": (casa, "ruta personal"),
        "escapada.txt": (casa.replace("\\", "\\\\"), "ruta personal"),
        "sdk.txt": ("C\\:" + "/Users/" + "alguien/Sdk", "ruta personal"),
        "unix.txt": ("en /home" + "/alguien/x", "ruta personal"),
        "gitbash.txt": ("/c/Users" + "/alguien/x", "ruta personal"),
        "Codigo.kt": ("val pass" + 'word = "abcd1234"', "contraseña escrita"),
        "otro.properties": ("cla" + "ve=abcd1234", "contraseña escrita"),
        "correo.txt": (correo, "correo"),
        "usuario.txt": ("hola FULANITA.", "usuario"),
        "equipo.txt": ("pc-de-prueba", "equipo"),
        "nombre.txt": ("por Fulanita Pérez", "git global (name)"),
        "firma.txt": ("x=abrete-sesamo", "contraseña de la firma"),
        "almacen.jks": ("x", "archivo que no debe publicarse"),
        "local.properties": ("x", "archivo que no debe publicarse"),
        "de-fulanita.txt": ("x", "usuario"),
    }
    fallos = []

    def exigir(condicion, texto):
        if not condicion:
            fallos.append(texto)

    def reglas(revision):
        return {regla for _, regla in revision.hallazgos}

    with tempfile.TemporaryDirectory() as temporal:
        raiz = Path(temporal)

        def git(*orden, nombre="Lector de Documentos", correo_git="lector@example.invalid"):
            ejecutar(raiz, "-c", f"user.name={nombre}", "-c", f"user.email={correo_git}", "-c", "commit.gpgsign=false",
                     "-c", "core.autocrlf=false", "-c", "core.hooksPath=", *orden)

        def revisar(metodo, *args):
            r = Revision(datos)
            getattr(r, metodo)(*args)
            return r

        git("init", "-q")
        (raiz / "limpio.txt").write_text("Texto normal, lector@example.invalid", "utf-8")
        git("add", ".")
        git("commit", "-qm", "Primera")
        exigir(not revisar("archivos", raiz).hallazgos, "falso positivo en archivos limpios")
        exigir(not revisar("historial", raiz).hallazgos, "falso positivo en historial limpio")

        for nombre, (texto, regla) in muestras.items():
            (raiz / nombre).write_text(texto, "utf-8")
            exigir(regla in reglas(revisar("archivos", raiz)), f"archivo {nombre}")
            git("add", "-f", nombre)
            git("commit", "-qm", "Muestra")
            git("rm", "-qf", nombre)
            git("commit", "-qm", "Borrar")
            exigir(not revisar("archivos", raiz).hallazgos, f"restos de {nombre}")
        historial = revisar("historial", raiz)
        exigir({regla for _, regla in muestras.values()} <= reglas(historial), "historial borrado")
        salida = str(historial.hallazgos).lower()
        exigir(not any(s.lower() in salida for s in ("fulanita", "abrete-sesamo", token, correo)), "el informe muestra datos")

        git("commit", "-q", "--allow-empty", "-m", f"Aviso a {correo}")
        exigir(any("(commit)" in lugar and regla == "correo" for lugar, regla in revisar("historial", raiz).hallazgos),
               "mensaje de commit")
        git("commit", "-q", "--allow-empty", "-m", "Otro", nombre="Otra", correo_git="otra@example.com")
        exigir({"identidad no neutra (author)", "identidad no neutra (committer)"} <= reglas(revisar("historial", raiz)),
               "identidad de commit")

        def apk(nombre, contenido, cola=b""):
            ruta = raiz / "prueba.bin"
            with zipfile.ZipFile(ruta, "w", zipfile.ZIP_DEFLATED) as z:
                z.writestr(nombre, contenido)
            ruta.write_bytes(cola + ruta.read_bytes() if cola else ruta.read_bytes())
            return revisar("apk", ruta)

        exigir(not apk("classes.dex", b"\x00\x05hola\x00").hallazgos, "falso positivo en APK")
        # La longitud 0x41 es una «A» pegada a la cadena.
        exigir("usuario" in reglas(apk("classes.dex", b"\x00Afulanita y otras cosas\x00")), "cadena dex")
        exigir("usuario" in reglas(apk("resources.arsc", b"\x00AAfulanita\x00")), "recurso UTF-8")
        exigir("ruta personal" in reglas(apk("resources.arsc", casa.encode("utf-16-le"))), "recurso UTF-16")
        exigir("archivo que no debe publicarse" in reglas(apk("META-INF/version-control-info.textproto", b"")), "META-INF")
        exigir("usuario" in reglas(apk("a", b"", cola=b"CN=Fulanita ")), "certificado")
    return fallos


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    p = argparse.ArgumentParser(description="Busca datos privados antes de publicar.")
    p.add_argument("--raiz", type=Path, default=Path(__file__).resolve().parent.parent)
    p.add_argument("--apk", type=Path)
    p.add_argument("--notas", type=Path)
    p.add_argument("--autoprueba", action="store_true")
    p.add_argument("--sin-equipo", action="store_true",
                   help="no busca los datos del equipo donde se ejecuta (para un servidor que no es el del autor)")
    a = p.parse_args()
    try:
        if a.autoprueba:
            fallos = autoprueba()
            print("\n".join(f"No detectado: {f}" for f in fallos) or "Autoprueba correcta.")
            return 1 if fallos else 0
        raiz = a.raiz.resolve()
        r = Revision([] if a.sin_equipo else datos_del_equipo(raiz), repositorio_publico(raiz))
        r.archivos(raiz)
        r.historial(raiz)
        if a.notas:
            r.fuente("notas de la versión", a.notas.read_bytes())
        if a.apk:
            r.apk(a.apk)
    except (NoComprobable, OSError) as e:
        print(f"No se ha podido comprobar la privacidad: {e if isinstance(e, NoComprobable) else type(e).__name__}")
        return 2
    for lugar, regla in r.hallazgos:
        print(f"{lugar}: {regla}")
    print(f"{len(r.hallazgos)} hallazgos." if r.hallazgos else "Sin datos privados.")
    return 1 if r.hallazgos else 0


if __name__ == "__main__":
    sys.exit(main())
