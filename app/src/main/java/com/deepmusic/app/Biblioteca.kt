package com.deepmusic.app

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Una canción. Las de la biblioteca salen del almacenamiento con MediaStore y se referencian con su uri;
 * no se copian. Las temporales (carpeta reproducida o archivo "Abrir con") no se guardan en la biblioteca.
 */
data class Pista(
    val id: String,
    val nombre: String,
    val tamano: Long,
    var agregado: Long,
    val formato: String,      // extensión en mayúsculas: MP3, FLAC...
    var sr: Int?,            // frecuencia de muestreo en Hz
    var bits: Int?,          // profundidad en bits (solo FLAC por ahora)
    val artista: String = "",
    val album: String = "",
    val numero: Int = 0,      // número de pista dentro del álbum; 0 = desconocido
    val uri: String = "",     // content:// del almacenamiento
    var canales: Int? = null,
    var kbps: Int? = null,
    var dur: Double = 0.0,    // duración en segundos
    var medida: Boolean = false,   // true cuando ya se leyeron sus datos técnicos
    val temporal: Boolean = false,
    val carpeta: String = ""       // carpeta relativa dentro de la carpeta reproducida
) {
    /** Dirección que usa el reproductor */
    fun uriReproduccion(ctx: Context): Uri {
        if (uri.isNotEmpty()) return Uri.parse(uri)
        return Uri.fromFile(File(File(ctx.filesDir, "music"), id + "." + formato.lowercase()))
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("nombre", nombre)
        put("tamano", tamano)
        put("agregado", agregado)
        put("formato", formato)
        put("sr", sr ?: JSONObject.NULL)
        put("bits", bits ?: JSONObject.NULL)
        put("artista", artista)
        put("album", album)
        put("numero", numero)
        put("uri", uri)
        put("canales", canales ?: JSONObject.NULL)
        put("kbps", kbps ?: JSONObject.NULL)
        put("dur", dur)
        put("medida", medida)
        put("temporal", temporal)
        put("carpeta", carpeta)
    }

    companion object {
        fun desdeJson(o: JSONObject) = Pista(
            id = o.getString("id"),
            nombre = o.getString("nombre"),
            tamano = o.getLong("tamano"),
            agregado = o.getLong("agregado"),
            formato = o.getString("formato"),
            sr = if (o.isNull("sr")) null else o.getInt("sr"),
            bits = if (o.isNull("bits")) null else o.getInt("bits"),
            artista = o.optString("artista", ""),
            album = o.optString("album", ""),
            numero = o.optInt("numero", 0),
            uri = o.optString("uri", ""),
            canales = if (o.isNull("canales")) null else o.optInt("canales"),
            kbps = if (o.isNull("kbps")) null else o.optInt("kbps"),
            dur = o.optDouble("dur", 0.0),
            medida = o.optBoolean("medida", false)
        )
    }
}

/** Un álbum: sus canciones ordenadas por número de pista. */
data class Album(
    val clave: String,        // vacía para "Sin álbum"
    val nombre: String,
    val artista: String,
    val pistas: List<Pista>
) {
    /** Último agregado de sus canciones; sirve para ordenar por "último agregado". */
    val agregado: Long get() = pistas.maxOfOrNull { it.agregado } ?: 0L
}

/** Datos técnicos leídos de un archivo: frecuencia, bits, canales, tasa de bits y duración. */
class Tecnico(val sr: Int?, val bits: Int?, val canales: Int?, val kbps: Int?, val dur: Double)

/** Biblioteca: la música del celular, leída con MediaStore. */
object Biblioteca {
    val pistas = mutableListOf<Pista>()

    /** Canciones que el usuario quitó de la app. Sus archivos originales no se tocan. */
    private val ocultas = mutableSetOf<String>()

    /** Canciones temporales que suenan ahora (carpeta reproducida o archivo abierto desde otra app). */
    private val temporales = HashMap<String, Pista>()

    /** Imagen de la carpeta de cada canción temporal, por si el archivo no trae carátula. */
    private val portadasExternas = HashMap<String, Uri>()

    private fun indiceArchivo(ctx: Context) = File(ctx.filesDir, "biblioteca.json")
    private fun ocultasArchivo(ctx: Context) = File(ctx.filesDir, "ocultas.json")
    private fun listasArchivo(ctx: Context) = File(ctx.filesDir, "listas.json")
    private fun carpetaCaratulas(ctx: Context) = File(ctx.filesDir, "covers").apply { mkdirs() }

    fun cargar(ctx: Context) {
        pistas.clear()
        ocultas.clear()
        try {
            val f = indiceArchivo(ctx)
            if (f.exists()) {
                val arr = JSONArray(f.readText())
                for (i in 0 until arr.length()) pistas.add(Pista.desdeJson(arr.getJSONObject(i)))
            }
        } catch (e: Exception) {
            pistas.clear()
        }
        try {
            val f = ocultasArchivo(ctx)
            if (f.exists()) {
                val arr = JSONArray(f.readText())
                for (i in 0 until arr.length()) ocultas.add(arr.getString(i))
            }
        } catch (e: Exception) {
            ocultas.clear()
        }
        pistas.sortBy { it.agregado }
    }

    fun guardar(ctx: Context) {
        val arr = JSONArray()
        pistas.forEach { arr.put(it.toJson()) }
        indiceArchivo(ctx).writeText(arr.toString())
        val oc = JSONArray()
        ocultas.forEach { oc.put(it) }
        ocultasArchivo(ctx).writeText(oc.toString())
    }

    /** Listas de reproducción: JSON que escribe la página y guarda la app */
    fun leerListas(ctx: Context): String = try {
        listasArchivo(ctx).takeIf { it.exists() }?.readText() ?: "[]"
    } catch (e: Exception) {
        "[]"
    }

    fun guardarListas(ctx: Context, json: String) {
        try {
            listasArchivo(ctx).writeText(json)
        } catch (e: Exception) {
            // sin espacio: se conservan las listas anteriores
        }
    }

    /** Registra las canciones de una carpeta reproducida (reemplaza las anteriores). No entran a la biblioteca. */
    fun cambiarTemporales(lista: List<Pista>, portadas: Map<String, Uri> = emptyMap()) {
        temporales.clear()
        portadasExternas.clear()
        lista.forEach { temporales[it.id] = it }
        portadasExternas.putAll(portadas)
    }

    fun agregarTemporal(p: Pista) {
        temporales[p.id] = p
    }

    /** Busca una canción por id, en la biblioteca o entre las temporales */
    fun buscarPista(id: String): Pista? = pistas.firstOrNull { it.id == id } ?: temporales[id]

    /**
     * Lee la música del celular con MediaStore y la agrega a la biblioteca.
     * Debe llamarse en un hilo secundario y con el permiso de audio concedido.
     * Devuelve cuántas canciones nuevas encontró.
     */
    fun escanear(ctx: Context): Int = aplicarEscaneo(ctx, leerAlmacenamiento(ctx))

    /** Aplica lo que se leyó del celular a la lista. Debe llamarse en el hilo principal. */
    fun aplicarEscaneo(ctx: Context, encontradas: List<Pista>): Int {
        val vigentes = encontradas.map { it.id }.toHashSet()
        // Quita las del almacenamiento que ya no existen en el celular
        pistas.removeAll { it.uri.startsWith("content://") && it.id !in vigentes }
        val presentes = pistas.map { it.id }.toHashSet()
        var nuevas = 0
        for (p in encontradas) {
            if (p.id in presentes || p.id in ocultas) continue
            pistas.add(p)
            nuevas++
        }
        pistas.sortBy { it.agregado }
        guardar(ctx)
        return nuevas
    }

    /** Lee las canciones del celular. Puede llamarse en un hilo secundario: no toca la lista. */
    fun leerAlmacenamiento(ctx: Context): List<Pista> {
        val lista = mutableListOf<Pista>()
        val proyeccion = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DURATION
        )
        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            proyeccion,
            MediaStore.Audio.Media.IS_MUSIC + " != 0",
            null,
            null
        )?.use { c ->
            while (c.moveToNext()) {
                val mediaId = c.getLong(0)
                val titulo = c.getString(1)?.trim().orEmpty()
                val nombreArchivo = c.getString(6) ?: ""
                val track = c.getInt(4)
                val uriCancion = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId)
                lista.add(
                    Pista(
                        id = "m" + mediaId,
                        nombre = titulo.ifBlank { nombreArchivo.substringBeforeLast('.') },
                        tamano = c.getLong(5),
                        agregado = c.getLong(7) * 1000L,      // DATE_ADDED viene en segundos
                        formato = nombreArchivo.substringAfterLast('.', "audio").uppercase(),
                        sr = null,
                        bits = null,
                        artista = c.getString(2)?.trim().orEmpty(),
                        album = c.getString(3)?.trim().orEmpty(),
                        numero = if (track >= 1000) track % 1000 else track,  // algunos traen disco*1000+pista
                        uri = uriCancion.toString(),
                        dur = c.getLong(8) / 1000.0
                    )
                )
            }
        }
        return lista
    }

    /** Lee frecuencia, canales, bits y tasa de bits de un archivo. Puede tardar: llamar en un hilo secundario. */
    fun medirTecnico(ctx: Context, p: Pista): Tecnico {
        var sr: Int? = null
        var canales: Int? = null
        var kbps: Int? = null
        var dur = 0.0
        val uri = p.uriReproduccion(ctx)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(ctx, uri, null)
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("audio/")) continue
                if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) canales = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (f.containsKey(MediaFormat.KEY_BIT_RATE)) kbps = f.getInteger(MediaFormat.KEY_BIT_RATE) / 1000
                if (f.containsKey(MediaFormat.KEY_DURATION)) dur = f.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0
                break
            }
        } catch (e: Exception) {
            // archivo que Android no puede abrir: se queda sin estos datos
        } finally {
            extractor.release()
        }
        val bits = if (p.formato == "FLAC") bitsFlac(ctx, uri) else null
        return Tecnico(sr, bits, canales, kbps, if (p.dur > 0) p.dur else dur)
    }

    /** Profundidad de bits del primer bloque STREAMINFO de un FLAC (mismo cálculo que la versión web) */
    private fun bitsFlac(ctx: Context, uri: Uri): Int? = try {
        ctx.contentResolver.openInputStream(uri)?.use { s ->
            val b = ByteArray(26)
            var leidos = 0
            while (leidos < b.size) {
                val n = s.read(b, leidos, b.size - leidos)
                if (n <= 0) break
                leidos += n
            }
            // 4 bytes "fLaC", 4 de cabecera del bloque; luego el STREAMINFO: en el byte 20 y 21 van los bits
            if (leidos < b.size || String(b, 0, 4, Charsets.US_ASCII) != "fLaC") null
            else (((b[20].toInt() and 1) shl 4) or ((b[21].toInt() and 0xFF) shr 4)) + 1
        }
    } catch (e: Exception) {
        null
    }

    /** Guarda los datos técnicos medidos en segundo plano y los escribe en el archivo de la biblioteca */
    fun aplicarTecnico(ctx: Context, mapa: Map<String, Tecnico>) {
        pistas.forEach { p ->
            val t = mapa[p.id] ?: return@forEach
            p.sr = t.sr ?: p.sr
            p.bits = t.bits ?: p.bits
            p.canales = t.canales ?: p.canales
            p.kbps = t.kbps ?: p.kbps
            if (t.dur > 0) p.dur = t.dur
            p.medida = true
        }
        guardar(ctx)
    }

    /** Quita canciones de la app. Las del almacenamiento solo se ocultan; las copias antiguas sí se borran. */
    fun quitar(ctx: Context, ids: Collection<String>) {
        val conjunto = ids.toHashSet()
        val carpeta = carpetaCaratulas(ctx)
        pistas.filter { it.id in conjunto }.forEach { p ->
            if (p.uri.isEmpty()) File(File(ctx.filesDir, "music"), p.id + "." + p.formato.lowercase()).delete()
            else ocultas.add(p.id)
            File(carpeta, p.id + ".jpg").delete()
            File(carpeta, p.id + ".none").delete()
        }
        pistas.removeAll { it.id in conjunto }
        guardar(ctx)
    }

    /** Carátula de una canción. Se lee del archivo la primera vez y queda en caché. Null si no tiene. */
    fun caratula(ctx: Context, p: Pista): File? {
        val carpeta = carpetaCaratulas(ctx)
        val jpg = File(carpeta, p.id + ".jpg")
        if (jpg.exists()) return jpg
        val marca = File(carpeta, p.id + ".none")
        if (marca.exists()) return null
        val mr = MediaMetadataRetriever()
        try {
            mr.setDataSource(ctx, p.uriReproduccion(ctx))
            val bytes = mr.embeddedPicture
            var bmp = if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
            // Si el archivo no trae carátula, se usa la imagen de su carpeta (cover.jpg, folder.png...)
            if (bmp == null) {
                portadasExternas[p.id]?.let { u ->
                    bmp = try {
                        ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it) }
                    } catch (e: Exception) {
                        null
                    }
                }
            }
            if (bmp != null) {
                val original: Bitmap = bmp!!
                val escala = minOf(1f, 512f / maxOf(original.width, original.height))
                val chica = Bitmap.createScaledBitmap(
                    original,
                    (original.width * escala).toInt().coerceAtLeast(1),
                    (original.height * escala).toInt().coerceAtLeast(1),
                    true
                )
                FileOutputStream(jpg).use { chica.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                return jpg
            }
        } catch (e: Exception) {
            // Sin carátula legible: se marca abajo para no intentarlo otra vez
        } finally {
            mr.release()
        }
        marca.createNewFile()
        return null
    }
}
