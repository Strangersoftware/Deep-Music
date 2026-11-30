package com.deepmusic.app

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/** Una canción de la biblioteca. Las del almacenamiento se referencian con su uri; no se copian. */
data class Pista(
    val id: String,
    val nombre: String,
    val tamano: Long,
    var agregado: Long,
    val formato: String,      // extensión en mayúsculas: MP3, FLAC...
    val sr: Int?,
    val bits: Int?,
    val artista: String = "",
    val album: String = "",
    val numero: Int = 0,      // número de pista dentro del álbum; 0 = desconocido
    val uri: String = ""      // content:// del almacenamiento; vacío en las copias antiguas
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
            uri = o.optString("uri", "")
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

/** Biblioteca: la música del celular, leída con MediaStore. */
object Biblioteca {
    val pistas = mutableListOf<Pista>()

    /** Canciones que el usuario quitó de la app. Sus archivos originales no se tocan. */
    private val ocultas = mutableSetOf<String>()

    private fun indiceArchivo(ctx: Context) = File(ctx.filesDir, "biblioteca.json")
    private fun ocultasArchivo(ctx: Context) = File(ctx.filesDir, "ocultas.json")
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
            MediaStore.Audio.Media.DATE_ADDED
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
                        uri = uriCancion.toString()
                    )
                )
            }
        }
        return lista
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

    /** Agrupa las canciones por álbum. Las que no tienen álbum van al final. */
    fun albumes(): List<Album> {
        return pistas
            .groupBy { if (it.album.isBlank()) "" else it.album + "\u0001" + it.artista }
            .map { (clave, lista) ->
                val ordenadas = lista.sortedWith(
                    compareBy<Pista> { if (it.numero == 0) Int.MAX_VALUE else it.numero }
                        .thenBy { it.nombre.lowercase() }
                )
                val primera = ordenadas.first()
                Album(
                    clave = clave,
                    nombre = if (clave.isEmpty()) "Sin álbum" else primera.album,
                    artista = primera.artista.ifBlank { "Desconocido" },
                    pistas = ordenadas
                )
            }
            .sortedWith(compareBy<Album> { it.clave.isEmpty() }.thenBy { it.nombre.lowercase() })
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
            val bmp = if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
            if (bmp != null) {
                val escala = minOf(1f, 512f / maxOf(bmp.width, bmp.height))
                val chica = Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * escala).toInt().coerceAtLeast(1),
                    (bmp.height * escala).toInt().coerceAtLeast(1),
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
