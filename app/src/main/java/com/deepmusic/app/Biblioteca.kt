package com.deepmusic.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Una canción guardada dentro de la app. */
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
    val numero: Int = 0       // número de pista dentro del álbum; 0 = desconocido
) {
    fun archivo(ctx: Context): File =
        File(File(ctx.filesDir, "music"), id + "." + formato.lowercase())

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
            numero = o.optInt("numero", 0)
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

/** Lista de canciones guardada en el almacenamiento privado de la app. */
object Biblioteca {
    val pistas = mutableListOf<Pista>()

    private fun carpeta(ctx: Context): File = File(ctx.filesDir, "music").apply { mkdirs() }
    private fun indiceArchivo(ctx: Context): File = File(ctx.filesDir, "biblioteca.json")

    fun cargar(ctx: Context) {
        pistas.clear()
        val f = indiceArchivo(ctx)
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) pistas.add(Pista.desdeJson(arr.getJSONObject(i)))
            pistas.sortBy { it.agregado }
        } catch (e: Exception) {
            pistas.clear()
        }
    }

    fun guardar(ctx: Context) {
        val arr = JSONArray()
        pistas.forEach { arr.put(it.toJson()) }
        indiceArchivo(ctx).writeText(arr.toString())
    }

    /** Copia los archivos elegidos a la app. Se puede llamar desde otro hilo. */
    fun copiar(ctx: Context, uris: List<Uri>): List<Pista> {
        val ahora = System.currentTimeMillis()
        val nuevas = mutableListOf<Pista>()
        uris.forEachIndexed { i, uri ->
            val nombreOriginal = nombreDe(ctx, uri)
            val ext = nombreOriginal.substringAfterLast('.', "audio").lowercase()
            val id = "t" + ahora + "_" + i + "_" + UUID.randomUUID().toString().take(5)
            val destino = File(carpeta(ctx), id + "." + ext)
            val copiado = try {
                ctx.contentResolver.openInputStream(uri)?.use { ins ->
                    FileOutputStream(destino).use { outs -> ins.copyTo(outs) }
                } != null
            } catch (e: Exception) {
                false
            }
            if (!copiado) {
                destino.delete()
                return@forEachIndexed
            }
            val (sr, bits) = leerInfo(destino)
            val etiquetas = leerEtiquetas(destino)
            nuevas.add(
                Pista(
                    id = id,
                    nombre = etiquetas.titulo.ifBlank { nombreOriginal.substringBeforeLast('.') },
                    tamano = destino.length(),
                    agregado = ahora + i,
                    formato = ext.uppercase(),
                    sr = sr,
                    bits = bits,
                    artista = etiquetas.artista,
                    album = etiquetas.album,
                    numero = etiquetas.numero
                )
            )
        }
        return nuevas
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

    /** Agrega al final de la lista (debe llamarse en el hilo principal). */
    fun incorporar(ctx: Context, nuevas: List<Pista>) {
        pistas.addAll(nuevas)
        guardar(ctx)
    }

    fun borrar(ctx: Context, id: String) {
        pistas.removeAll { it.id == id }
        carpeta(ctx).listFiles()?.filter { it.name.startsWith("$id.") }?.forEach { it.delete() }
        guardar(ctx)
    }

    fun limpiar(ctx: Context) {
        pistas.clear()
        carpeta(ctx).listFiles()?.forEach { it.delete() }
        guardar(ctx)
    }

    fun mover(ctx: Context, desde: Int, hasta: Int) {
        val p = pistas.removeAt(desde)
        pistas.add(hasta, p)
        pistas.forEachIndexed { i, x -> x.agregado = i.toLong() }
        guardar(ctx)
    }

    private fun nombreDe(ctx: Context, uri: Uri): String {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: "audio"
            }
        } catch (e: Exception) {
            // se usa el nombre de respaldo
        }
        return uri.lastPathSegment ?: "audio"
    }

    private data class Etiquetas(val titulo: String, val artista: String, val album: String, val numero: Int)

    /** Título, artista, álbum y número de pista desde las etiquetas del archivo */
    private fun leerEtiquetas(f: File): Etiquetas {
        val mr = MediaMetadataRetriever()
        return try {
            mr.setDataSource(f.absolutePath)
            Etiquetas(
                titulo = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim().orEmpty(),
                artista = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim().orEmpty(),
                album = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim().orEmpty(),
                // A veces viene como "3/12": solo interesa el 3
                numero = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                    ?.substringBefore('/')?.trim()?.toIntOrNull() ?: 0
            )
        } catch (e: Exception) {
            Etiquetas("", "", "", 0)
        } finally {
            mr.release()
        }
    }

    /** Frecuencia de muestreo y bits, leyendo solo el inicio del archivo */
    private fun leerInfo(f: File): Pair<Int?, Int?> {
        val b = ByteArray(65536)
        val n = try { f.inputStream().use { it.read(b) } } catch (e: Exception) { -1 }
        if (n < 36) return Pair(null, null)
        fun u(i: Int): Int = b[i].toInt() and 0xFF
        fun t(o: Int, len: Int): String = String(b, o, len, Charsets.ISO_8859_1)

        if (t(0, 4) == "fLaC") {
            val sr = (u(18) shl 12) or (u(19) shl 4) or (u(20) shr 4)
            val bits = (((u(20) and 1) shl 4) or (u(21) shr 4)) + 1
            return Pair(sr, bits)
        }
        if (t(0, 4) == "RIFF" && t(8, 4) == "WAVE") {
            val sr = u(24) or (u(25) shl 8) or (u(26) shl 16) or (u(27) shl 24)
            val bits = u(34) or (u(35) shl 8)
            return Pair(sr, bits)
        }
        val tabla = mapOf(
            3 to intArrayOf(44100, 48000, 32000),
            2 to intArrayOf(22050, 24000, 16000),
            0 to intArrayOf(11025, 12000, 8000)
        )
        for (i in 0 until n - 4) {
            if (u(i) == 0xFF && (u(i + 1) and 0xE0) == 0xE0) {
                val ver = (u(i + 1) shr 3) and 3
                val lay = (u(i + 1) shr 1) and 3
                val idx = (u(i + 2) shr 2) and 3
                if (ver == 1 || lay == 0 || idx == 3) continue
                val arr = tabla[ver] ?: continue
                return Pair(arr[idx], null)
            }
        }
        return Pair(null, null)
    }
}
