package com.lectordocumentos.app.pruebas;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/**
 * Sirve PDF por content:// desde otra app. En Java porque corre en su propio proceso,
 * donde no está la biblioteca de Kotlin del lector.
 */
public final class ProveedorPruebas extends ContentProvider {

    private File archivo(Uri uri) throws FileNotFoundException {
        String nombre = uri.getLastPathSegment();
        if (nombre == null || nombre.isEmpty() || nombre.contains("/") || nombre.equals("..")) {
            throw new FileNotFoundException("Nombre no válido");
        }
        return new File(getContext().getFilesDir(), nombre);
    }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) { return "application/pdf"; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String modo) throws FileNotFoundException {
        return ParcelFileDescriptor.open(archivo(uri), ParcelFileDescriptor.parseMode(modo));
    }

    @Override
    public Cursor query(Uri uri, String[] columnas, String filtro, String[] valores, String orden) {
        File f;
        try {
            f = archivo(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        if (columnas == null) {
            columnas = new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        }
        MatrixCursor cursor = new MatrixCursor(columnas, 1);
        MatrixCursor.RowBuilder fila = cursor.newRow();
        for (String c : columnas) {
            if (OpenableColumns.DISPLAY_NAME.equals(c)) fila.add(c, f.getName());
            else if (OpenableColumns.SIZE.equals(c)) fila.add(c, f.length());
        }
        return cursor;
    }

    @Override public Uri insert(Uri uri, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
