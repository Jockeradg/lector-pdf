# Lector de Documentos

Lector de PDF para Android, sencillo y sin anuncios, optimizado para el Google Pixel 8.

- Abre PDF desde Drive, Gmail, WhatsApp, Archivos o la propia app.
- Antes de abrir un PDF lo copia entero y comprueba que está completo; el documento no se enseña hasta que su página está dibujada.
- Vista en bloque con todas las páginas, para moverse por documentos largos.
- Búsqueda, zoom, selección de texto, salto a una página y contraseñas.
- Recuerda la página de cada documento.
- Requiere Android 15 o posterior.

## Seguridad y privacidad

- El PDF se procesa siempre en un proceso aislado, sin acceso a los archivos de la app ni a internet.
- No ejecuta el código ni las acciones incrustadas en los PDF.
- Los enlaces web muestran su dirección y piden confirmación; los demás se bloquean.
- No pide permisos de almacenamiento, contactos ni ubicación. No envía datos: solo usa internet para buscar actualizaciones en este repositorio.
- Solo instala una actualización si su suma SHA-256 coincide con la publicada y está firmada con la misma clave que la app instalada. Android vuelve a comprobar la firma.
- Cada versión pasa una [revisión automática](.github/workflows/seguridad.yml) antes de ofrecerse a los teléfonos: claves y datos privados, fallos del código, componentes con vulnerabilidades conocidas, PDF maliciosos y firma. Se repite cada semana.
- El motor que interpreta los PDF es parte de Android y se corrige con sus actualizaciones: conviene tenerlas al día.

## Instalar

Descarga el archivo `.apk` de la [última versión](../../releases/latest) y ábrelo en el teléfono. Después, la app se actualiza desde su menú, en «Buscar actualización».

### Comprobar la primera descarga

La clave pública está en [firma-publica.crt](firma-publica.crt). Con las herramientas de Android, `apksigner verify --print-certs lector-X.Y.Z.apk` debe mostrar esta huella SHA-256:

```
fbff7102797c693004dc34ce0aa451c7cfef5e6b7c1c24b4450d5a997211da06
```

## Desarrollo

Kotlin, Jetpack Compose y `androidx.pdf`. Compila con `gradlew assembleDebug`. Las pruebas están en [pruebas](pruebas/README.md) y la publicación de versiones, en `herramientas/publicar.ps1`.
