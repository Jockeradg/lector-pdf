package com.lectordocumentos.app.actualizar

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.content.pm.PackageManager
import android.content.pm.PackageManager.PackageInfoFlags
import com.lectordocumentos.app.R
import java.io.File
import java.io.IOException

internal object Instalador {
    private val FIRMAS = PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())

    /** Exige la misma app, una versión superior y la misma firma que la instalada. */
    fun comprobar(contexto: Context, apk: File) {
        val gestor = contexto.packageManager
        val nueva = gestor.getPackageArchiveInfo(apk.path, FIRMAS)
            ?: throw ErrorActualizar(R.string.actualizar_error_apk)
        val instalada = gestor.getPackageInfo(contexto.packageName, FIRMAS)
        if (nueva.packageName != instalada.packageName) throw ErrorActualizar(R.string.actualizar_error_apk)
        if (nueva.longVersionCode <= instalada.longVersionCode) {
            throw ErrorActualizar(R.string.actualizar_error_antigua)
        }
        val firmantes = firmantes(nueva)
        if (firmantes.isEmpty() || firmantes != firmantes(instalada)) {
            throw ErrorActualizar(R.string.actualizar_error_firma)
        }
    }

    private fun firmantes(info: PackageInfo) = info.signingInfo?.apkContentsSigners.orEmpty().toSet()

    /** Entrega el APK al sistema y devuelve la sesión; el resultado llega a [ReceptorInstalacion]. */
    fun instalar(contexto: Context, apk: File, alCrear: (Int) -> Unit) {
        val instalador = contexto.packageManager.packageInstaller
        try {
            instalador.mySessions.forEach { instalador.abandonar(it.sessionId) }
            val parametros = SessionParams(SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(contexto.packageName)
                setSize(apk.length())
                setInstallReason(PackageManager.INSTALL_REASON_USER)
                setRequireUserAction(SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = instalador.createSession(parametros)
            alCrear(id)
            try {
                instalador.openSession(id).use { sesion ->
                    sesion.openWrite("base.apk", 0, apk.length()).use { salida ->
                        apk.inputStream().use { it.copyTo(salida) }
                        sesion.fsync(salida)
                    }
                    sesion.commit(avisoDeResultado(contexto, id))
                }
            } catch (e: Exception) {
                instalador.abandonar(id)
                throw e
            }
        } catch (e: IOException) {
            throw ErrorActualizar(R.string.actualizar_error_espacio, e)
        } catch (e: SecurityException) {
            throw ErrorActualizar(R.string.actualizar_error_bloqueada, e)
        } catch (e: IllegalStateException) {
            throw ErrorActualizar(R.string.actualizar_error_instalar, e)
        }
    }

    private fun PackageInstaller.abandonar(id: Int) {
        try {
            abandonSession(id)
        } catch (_: SecurityException) {
            // Ya había terminado.
        }
    }

    // Mutable porque el sistema añade el resultado al intent; por eso es explícito.
    private fun avisoDeResultado(contexto: Context, id: Int) = PendingIntent.getBroadcast(
        contexto,
        id,
        Intent(contexto, ReceptorInstalacion::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    ).intentSender
}

class ReceptorInstalacion : BroadcastReceiver() {
    override fun onReceive(contexto: Context, intent: Intent) {
        val sesion = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    ?.let { Actualizador.pedirConfirmacion(sesion, it) }
            PackageInstaller.STATUS_SUCCESS -> Actualizador.terminar(sesion, null)
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                Actualizador.terminar(sesion, R.string.actualizar_error_cancelada)
            PackageInstaller.STATUS_FAILURE_BLOCKED ->
                Actualizador.terminar(sesion, R.string.actualizar_error_bloqueada)
            PackageInstaller.STATUS_FAILURE_STORAGE ->
                Actualizador.terminar(sesion, R.string.actualizar_error_espacio)
            else -> Actualizador.terminar(sesion, R.string.actualizar_error_instalar)
        }
    }
}
