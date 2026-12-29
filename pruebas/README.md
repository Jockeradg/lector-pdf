# Pruebas del lector

PDF sintéticos y un script que los abre en un emulador mediante adb. Los PDF y las capturas no se guardan en el repositorio.

## Uso

Desde la raíz del proyecto, en Windows:

```
python -m venv pruebas\.venv
pruebas\.venv\Scripts\python -m pip install -r pruebas\requirements.txt
pruebas\.venv\Scripts\python pruebas\generar_pdfs.py
gradlew assembleDebug assembleDebugAndroidTest
pruebas\.venv\Scripts\python pruebas\probar.py --serie emulator-5554 --grupo 1
```

- `--listar` muestra los grupos (1 a 12, pensados para durar alrededor de un minuto) y `--casos` elige casos sueltos.
- `--casos blanco:largo --repeticiones 10` repite aperturas en frío; `--tolerancia` son los ms vacíos admitidos al entrar.
- `--fuente proveedor` sirve los PDF desde una app auxiliar (`app/src/androidTest`), por si Android no deja a adb ceder los de MediaStore.
- `--borrar-datos` vacía la app de pruebas; `--limpiar` quita del dispositivo los PDF y las apps de prueba.
- Se niega a usar un teléfono salvo con `--permitir-telefono`. Solo toca la app `.pruebas`, no la definitiva.
- adb se busca en `ANDROID_HOME`, en `local.properties` y en el PATH.
- Salida: 0 todo bien, 1 algún fallo, 2 no se pudo empezar. Capturas en `pruebas/salida/`.

## Resultado esperado

| Caso | Archivo | Resultado |
|---|---|---|
| una | 1 página | Se abre |
| largo | 600 páginas, enlaces e índice | Se abre |
| primera_blanca | Primera página vacía de verdad | Se abre sin quedarse cargando |
| escaneado | Imágenes tipo escáner | Se abre |
| mixto | Horizontal y tamaños mezclados | Se abre |
| enorme | Cartel de 74 x 74 cm | Se abre |
| clave | AES-256, contraseña `prueba` | Pide contraseña |
| clave128 | AES-128, contraseña `prueba` | Pide contraseña |
| propietario | Solo contraseña de propietario | Se abre sin pedir nada |
| xref | Índice interno dañado, recuperable | Se abre |
| truncado | Cortado, sin catálogo | Error claro |
| vacio | Cero bytes | Error claro |
| texto | Texto con extensión .pdf | Error claro |
| nombre | Tildes, espacios y emoji | Se abre |
| nombre_largo | Nombre muy largo | Se abre |
| basura | Bytes sobrantes antes de `%PDF-` | Se abre |
| formulario | Formulario y anotaciones | Se abre |
| grande | Unos 60 MB | Se abre |
| alfabetos | Griego, ruso, hebreo, japonés, chino y coreano | Se abre |
| activo | JavaScript, programas, envíos y adjuntos automáticos | Se abre y no ejecuta nada |
| enlaces | Enlaces web y enlaces peligrosos | Web con confirmación; el resto, bloqueado |
| bomba, bucle, anidado | Archivos hechos para agotar la memoria o colgar | Se abre o error claro, sin cierre |

## Cómo sabe qué página se ve

Cada página lleva una tira de colores con su número, que el script lee en la captura, también con los colores invertidos.
En los casos `blanco`, captura sin parar desde que se abre el documento y falla si la zona de la página queda vacía.
Los casos `recorrido` borran los datos, abren el PDF por primera vez y lo recorren despacio y deprisa: ninguna página puede quedar vacía ni a medias.
Entre dos capturas pasan unas décimas de segundo: un parpadeo más corto puede escaparse.
