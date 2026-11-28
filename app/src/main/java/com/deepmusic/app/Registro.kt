package com.deepmusic.app

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Registro de eventos de la app: se guarda en un archivo y también en Logcat. */
object Registro {
    private const val ARCHIVO = "registro.txt"
    private const val MAXIMO_LINEAS = 1000
    private var contexto: Context? = null
    private val formato = SimpleDateFormat("dd HH:mm:ss.SSS", Locale.US)

    fun iniciar(ctx: Context) {
        contexto = ctx.applicationContext
    }

    @Synchronized
    fun anotar(etiqueta: String, mensaje: String) {
        val linea = "${formato.format(Date())} [$etiqueta] $mensaje"
        Log.i("DeepMusic", linea)
        val c = contexto ?: return
        try {
            val f = File(c.filesDir, ARCHIVO)
            val previas = if (f.exists()) f.readLines() else emptyList()
            val nuevas = (previas + linea).takeLast(MAXIMO_LINEAS)
            f.writeText(nuevas.joinToString("\n") + "\n")
        } catch (e: Exception) {
            Log.e("DeepMusic", "No se pudo escribir el registro", e)
        }
    }

    fun texto(ctx: Context): String {
        val f = File(ctx.filesDir, ARCHIVO)
        return if (f.exists()) f.readText() else "(registro vacío)"
    }

    /** Guarda el registro como .txt en Descargas. Devuelve el nombre del archivo o null si falla. */
    fun guardarEnDescargas(ctx: Context): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        val marca = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val nombre = "registro-deep-music-$marca.txt"
        val resolver = ctx.contentResolver
        val valores = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, nombre)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, valores) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { it.write(texto(ctx).toByteArray()) }
            valores.clear()
            valores.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, valores, null, null)
            nombre
        } catch (e: Exception) {
            Log.e("DeepMusic", "No se pudo guardar el archivo", e)
            null
        }
    }
}
