"""Comprueba las protecciones propias de un lector de PDF, en el código y en el APK.

  python herramientas/comprobar_seguridad.py [--apk app.apk --version 1.1.0]

Con --apk exige además la firma de firma-publica.crt. Usa las build-tools de ANDROID_HOME o de
local.properties. Termina con 0 si todo está bien, 1 si algo falla y 2 si no se pudo comprobar.
"""
import argparse
import base64
import hashlib
import os
import re
import subprocess
import sys
from pathlib import Path

RAIZ = Path(__file__).resolve().parent.parent
PAQUETE = "com.lectordocumentos.app"

# Permitido y nada más: uno nuevo debe añadirse aquí a propósito.
PERMISOS = {
    "android.permission.INTERNET",
    "android.permission.REQUEST_INSTALL_PACKAGES",
    "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION",
    f"{PAQUETE}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
}
ACCESIBLES = {
    f"{PAQUETE}.inicio.MainActivity",
    f"{PAQUETE}.inicio.AbrirActivity",
    "androidx.profileinstaller.ProfileInstallReceiver",  # exige el permiso DUMP, solo del sistema
}
MOTOR = "androidx.pdf.service.PdfDocumentServiceImpl"

CODIGO_PROHIBIDO = {
    "lee PDF fuera del proceso aislado": r"android\.graphics\.pdf|\bPdfRenderer\w*\s*\(",
    "puede ejecutar código web": r"android\.webkit|\bWebView\b",
    "puede ejecutar programas o código externo": r"getRuntime\(\)|ProcessBuilder|DexClassLoader|PathClassLoader|System\.load",
    "relaja la seguridad de la conexión": r"TrustManager|HostnameVerifier|setSSLSocketFactory",
}


class NoComprobable(Exception):
    pass


def codigo():
    fallos = []
    for ruta in sorted((RAIZ / "app/src/main/java").rglob("*.kt")):
        texto = ruta.read_text("utf-8")
        for motivo, patron in CODIGO_PROHIBIDO.items():
            for m in re.finditer(patron, texto):
                linea = texto.count("\n", 0, m.start()) + 1
                fallos.append(f"{ruta.relative_to(RAIZ).as_posix()}:{linea}: {motivo}")
    return fallos


def herramienta(nombre):
    sdk = os.environ.get("ANDROID_HOME")
    propiedades = RAIZ / "local.properties"
    if propiedades.exists() and (m := re.search(r"(?m)^sdk\.dir\s*=\s*(.+)$", propiedades.read_text("utf-8"))):
        sdk = re.sub(r"\\(.)", r"\1", m[1].strip())
    candidatas = [r for r in Path(sdk or ".").glob(f"build-tools/*/{nombre}*") if r.stem == nombre]
    if not candidatas:
        raise NoComprobable(f"no se encuentra {nombre} en las build-tools")
    return max(candidatas, key=lambda r: [int(n) for n in re.findall(r"\d+", r.parent.name)])


def ejecutar(nombre, *orden):
    r = subprocess.run([str(herramienta(nombre)), *map(str, orden)], capture_output=True)
    return r.returncode, r.stdout.decode("utf-8", "replace")


def componentes(arbol):
    """[(tipo, {atributo: valor})] del manifiesto que imprime aapt2."""
    lista = []
    for linea in arbol.splitlines():
        if m := re.match(r"\s*E: ([\w-]+)", linea):
            lista.append((m[1], {}))
        elif lista and (m := re.match(r'\s*A: (?:\S+:)?(\w+)(?:\(0x\w+\))?=(?:"([^"]*)"|(\S+))', linea)):
            lista[-1][1][m[1]] = m[2] if m[2] is not None else m[3]
    return lista


def apk(ruta, version):
    fallos = []

    def exigir(condicion, texto):
        if not condicion:
            fallos.append(texto)

    pem = (RAIZ / "firma-publica.crt").read_text("ascii")
    publica = hashlib.sha256(base64.b64decode("".join(l for l in pem.split() if "-" not in l and l not in
                                                      ("BEGIN", "END")))).hexdigest()
    error, certificados = ejecutar("apksigner", "verify", "--print-certs", ruta)
    exigir(not error, "el APK no está bien firmado")
    huellas = set(re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", certificados))
    exigir(huellas == {publica}, "la firma no es la de firma-publica.crt")

    error, arbol = ejecutar("aapt2", "dump", "xmltree", "--file", "AndroidManifest.xml", ruta)
    if error:
        raise NoComprobable("no se puede leer el manifiesto del APK")
    lista = componentes(arbol)
    manifiesto = next(a for t, a in lista if t == "manifest")
    aplicacion = next(a for t, a in lista if t == "application")
    exigir(manifiesto.get("package") == PAQUETE, "el APK no es de esta app")
    exigir(not version or manifiesto.get("versionName") == version, f"el APK no es la versión {version}")
    permisos = {a.get("name") for t, a in lista if t.startswith("uses-permission")}
    exigir(permisos <= PERMISOS, f"permisos no previstos: {sorted(map(str, permisos - PERMISOS))}")
    exigir(aplicacion.get("debuggable", "false") == "false", "el APK es depurable")
    exigir(aplicacion.get("allowBackup") == "false", "permite copias de seguridad de los documentos")
    exigir(aplicacion.get("usesCleartextTraffic") == "false", "permite conexiones sin cifrar")
    partes = [(t, a) for t, a in lista if t in ("activity", "activity-alias", "service", "receiver", "provider")]
    accesibles = {a.get("name") for _, a in partes if a.get("exported") == "true"}
    exigir(accesibles <= ACCESIBLES, f"accesible desde otras apps: {sorted(map(str, accesibles - ACCESIBLES))}")
    motor = next((a for _, a in partes if a.get("name") == MOTOR), {})
    exigir(motor.get("isolatedProcess") == "true", "el motor de PDF no está aislado")
    return fallos


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    p = argparse.ArgumentParser(description="Comprueba las protecciones de la app.")
    p.add_argument("--apk", type=Path)
    p.add_argument("--version")
    a = p.parse_args()
    try:
        fallos = codigo() + (apk(a.apk, a.version) if a.apk else [])
    except (NoComprobable, OSError) as e:
        print(f"No se ha podido comprobar la seguridad: {e}")
        return 2
    print("\n".join(fallos) or "Protecciones en su sitio.")
    return 1 if fallos else 0


if __name__ == "__main__":
    sys.exit(main())
