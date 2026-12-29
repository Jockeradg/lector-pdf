# Lector de Documentos

Lector de PDF para Android, sencillo y sin anuncios, optimizado para el Google Pixel 8.

- Abre PDF desde Drive, Gmail, WhatsApp, Archivos o la propia app.
- Antes de abrir un PDF lo copia entero y comprueba que está completo; el documento no se enseña hasta que su página está dibujada.
- Búsqueda, zoom, selección de texto, salto a una página y contraseñas.
- Recuerda la página de cada documento.
- Requiere Android 15 o posterior.

## Seguridad y privacidad

- El PDF se procesa en un proceso aislado, sin acceso a los archivos de la app ni a internet.
- No ejecuta el código ni las acciones incrustadas en los PDF.
- Los enlaces web muestran su dirección y piden confirmación; los demás se bloquean.
- No pide permisos de almacenamiento, contactos ni ubicación. No envía datos: solo usa internet para buscar actualizaciones en este repositorio.
- Solo instala actualizaciones firmadas con la misma clave que la app instalada.

## Instalar

Descarga el archivo `.apk` de la [última versión](../../releases/latest) y ábrelo en el teléfono. Después, la app se actualiza desde su menú, en «Buscar actualización».

## Desarrollo

Kotlin, Jetpack Compose y `androidx.pdf`. Compila con `gradlew assembleDebug`. Las pruebas están en [pruebas](pruebas/README.md) y la publicación de versiones, en `herramientas/publicar.ps1`.
