package com.deepmusic.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import java.util.Locale

/**
 * Lee una carpeta elegida con el selector del sistema (ACTION_OPEN_DOCUMENT_TREE), con sus subcarpetas.
 * No pide permisos nuevos: el sistema da acceso solo a la carpeta que el usuario eligió.
 * Las canciones que devuelve son temporales: no se guardan en la biblioteca.
 */
object Carpetas {
    private val EXTENSIONES_AUDIO = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac")
    private val EXTENSIONES_IMAGEN = setOf("jpg", "jpeg", "png", "webp")
    private val NOMBRES_PORTADA = listOf("cover", "folder", "front", "album", "caratula", "carátula")
    private const val MIME_DIR = DocumentsContract.Document.MIME_TYPE_DIR

    private class Hijo(val id: String, val nombre: String, val mime: String, val tamano: Long)

    /** Devuelve las canciones de la carpeta; en [portadas] queda la imagen de la carpeta de cada una */
    fun leer(ctx: Context, arbol: Uri, portadas: MutableMap<String, Uri>): List<Pista> {
        val salida = mutableListOf<Pista>()
        recorrer(ctx, arbol, DocumentsContract.getTreeDocumentId(arbol), "", salida, portadas)
        salida.sortWith(compareBy<Pista>({ it.carpeta }, { it.numero }, { it.nombre.lowercase(Locale.ROOT) }))
        return salida
    }

    private fun extension(nombre: String) = nombre.substringAfterLast('.', "").lowercase(Locale.ROOT)

    private fun recorrer(
        ctx: Context,
        arbol: Uri,
        docId: String,
        ruta: String,
        salida: MutableList<Pista>,
        portadas: MutableMap<String, Uri>
    ) {
        val hijos = mutableListOf<Hijo>()
        val uriHijos = DocumentsContract.buildChildDocumentsUriUsingTree(arbol, docId)
        try {
            ctx.contentResolver.query(
                uriHijos,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE
                ),
                null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    hijos.add(
                        Hijo(
                            c.getString(0),
                            c.getString(1) ?: "",
                            c.getString(2) ?: "",
                            if (c.isNull(3)) 0L else c.getLong(3)
                        )
                    )
                }
            }
        } catch (e: Exception) {
            return   // carpeta que el sistema no deja leer
        }

        // Imagen de la carpeta: la que empieza por cover/folder/front..., o la primera que haya
        val imagenes = hijos.filter { it.mime.startsWith("image/") || extension(it.nombre) in EXTENSIONES_IMAGEN }
        val portada = imagenes.firstOrNull { img ->
            NOMBRES_PORTADA.any { img.nombre.lowercase(Locale.ROOT).startsWith(it) }
        } ?: imagenes.firstOrNull()
        val uriPortada = portada?.let { DocumentsContract.buildDocumentUriUsingTree(arbol, it.id) }

        for (h in hijos) {
            if (h.mime == MIME_DIR) continue
            if (!(h.mime.startsWith("audio/") || extension(h.nombre) in EXTENSIONES_AUDIO)) continue
            val docUri = DocumentsContract.buildDocumentUriUsingTree(arbol, h.id)
            val pista = pistaDe(ctx, docUri, h, ruta)
            salida.add(pista)
            if (uriPortada != null) portadas[pista.id] = uriPortada
        }

        for (h in hijos) {
            if (h.mime != MIME_DIR) continue
            val sub = if (ruta.isEmpty()) h.nombre else "$ruta/${h.nombre}"
            recorrer(ctx, arbol, h.id, sub, salida, portadas)
        }
    }

    /** Datos de una canción: etiquetas del archivo; si faltan, álbum y artista salen de los nombres de carpeta */
    private fun pistaDe(ctx: Context, docUri: Uri, h: Hijo, ruta: String): Pista {
        val partes = if (ruta.isEmpty()) emptyList() else ruta.split('/')
        var titulo: String? = null
        var artista: String? = null
        var album: String? = null
        var numero = 0
        var dur = 0.0
        val mr = MediaMetadataRetriever()
        try {
            mr.setDataSource(ctx, docUri)
            titulo = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()
            artista = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()
            album = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()
            numero = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                ?.substringBefore('/')?.trim()?.toIntOrNull() ?: 0
            dur = (mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
        } catch (e: Exception) {
            // sin etiquetas legibles: se usa el nombre del archivo
        } finally {
            mr.release()
        }
        val nombre = if (!titulo.isNullOrBlank()) titulo else h.nombre.substringBeforeLast('.')
        return Pista(
            id = "t" + Integer.toHexString(docUri.toString().hashCode()),
            nombre = nombre,
            tamano = h.tamano,
            agregado = System.currentTimeMillis(),
            formato = extension(h.nombre).uppercase(Locale.ROOT).ifEmpty { "AUDIO" },
            sr = null,
            bits = null,
            artista = if (!artista.isNullOrBlank()) artista else partes.getOrNull(partes.size - 2) ?: "",
            album = if (!album.isNullOrBlank()) album else partes.lastOrNull() ?: "",
            numero = numero,
            uri = docUri.toString(),
            dur = dur,
            temporal = true,
            carpeta = ruta
        )
    }
}
