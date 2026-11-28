package com.deepmusic.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Cola de reproducción: canción actual, repetir, aleatorio y el estado que ve la pantalla. */
object Reproductor {
    var player: ExoPlayer? = null

    /** Reproductor que ve la sesión y la notificación. Incluye siguiente y anterior de la cola. */
    var envoltorio: Player? = null

    private var contexto: Context? = null
    private var audio: AudioManager? = null
    private var foco: AudioFocusRequest? = null
    private var pausadoPorFoco = false
    private var caratulaBytes: ByteArray? = null

    var indice = -1
    var repetir = 0          // 0 = apagado, 1 = todas, 2 = una
    var aleatorio = false

    /** La pantalla se registra aquí para enterarse de los cambios. */
    var alCambiar: (() -> Unit)? = null

    private val cambiosFoco = AudioManager.OnAudioFocusChangeListener { cambio ->
        val p = player ?: return@OnAudioFocusChangeListener
        when (cambio) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                p.volume = 1f
                if (pausadoPorFoco) {
                    pausadoPorFoco = false
                    p.play()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> p.volume = 0.2f
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                // Llamadas o notificaciones: se pausa y se reanuda al recuperar el foco
                if (p.isPlaying) {
                    pausadoPorFoco = true
                    p.pause()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                // Otra app (por ejemplo, un video del feed) tomó el audio.
                // La música sigue sonando: solo se detiene con el botón de detener.
            }
        }
        notificar()
    }

    fun iniciar(p: ExoPlayer, ctx: Context) {
        player = p
        contexto = ctx.applicationContext
        audio = ctx.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        envoltorio = object : ForwardingPlayer(p) {
            override fun getAvailableCommands(): Player.Commands =
                super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()

            override fun hasNextMediaItem(): Boolean = Biblioteca.pistas.size > 1
            override fun hasPreviousMediaItem(): Boolean = Biblioteca.pistas.size > 1
            override fun seekToNext() = siguiente()
            override fun seekToNextMediaItem() = siguiente()
            override fun seekToPrevious() = anterior()
            override fun seekToPreviousMediaItem() = anterior()
        }

        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) alTerminar()
                notificar()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                notificar()
            }

            override fun onPlayerError(error: PlaybackException) {
                notificar()
            }
        })

        restaurar()
    }

    fun notificar() {
        guardarEstado()
        alCambiar?.invoke()
    }

    /** Carátula, artista y álbum se leen del propio archivo de audio y se guardan en caché */
    private fun datos(c: Context, pista: Pista): MediaMetadata {
        val archivo = pista.archivo(c)
        val carpeta = File(c.filesDir, "covers").apply { mkdirs() }
        val caratula = File(carpeta, pista.id + ".jpg")

        var artista: String? = null
        var album: String? = null
        val mr = MediaMetadataRetriever()
        try {
            mr.setDataSource(archivo.absolutePath)
            artista = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            album = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
            if (!caratula.exists()) {
                val original = mr.embeddedPicture
                if (original != null) {
                    val bmp = BitmapFactory.decodeByteArray(original, 0, original.size)
                    if (bmp != null) {
                        // Se reduce a 512 px para que no sea demasiado pesada para el sistema
                        val escala = minOf(1f, 512f / maxOf(bmp.width, bmp.height))
                        val chica = Bitmap.createScaledBitmap(
                            bmp,
                            (bmp.width * escala).toInt().coerceAtLeast(1),
                            (bmp.height * escala).toInt().coerceAtLeast(1),
                            true
                        )
                        caratula.outputStream().use { chica.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                    }
                }
            }
        } catch (e: Exception) {
            // Si el archivo no tiene etiquetas se usan los datos de respaldo
        } finally {
            mr.release()
        }

        // Respaldo: el icono de la app si la canción no trae carátula
        val bytes: ByteArray? = if (caratula.exists()) {
            caratula.readBytes()
        } else {
            if (caratulaBytes == null) {
                BitmapFactory.decodeResource(c.resources, R.mipmap.ic_launcher)?.let { bmp ->
                    val out = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    caratulaBytes = out.toByteArray()
                }
            }
            caratulaBytes
        }

        return MediaMetadata.Builder()
            .setTitle(pista.nombre)
            .setArtist(artista?.takeIf { it.isNotBlank() } ?: "Deep Music")
            .setAlbumTitle(album?.takeIf { it.isNotBlank() } ?: "Mi biblioteca")
            .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            .build()
    }

    /** Guarda canción, posición y modos para recuperarlos si la app se cierra */
    private fun guardarEstado() {
        val c = contexto ?: return
        val p = player ?: return
        c.getSharedPreferences("reproductor", Context.MODE_PRIVATE).edit()
            .putInt("indice", indice)
            .putLong("posicion", p.currentPosition)
            .putInt("repetir", repetir)
            .putBoolean("aleatorio", aleatorio)
            .apply()
    }

    /** Vuelve a cargar la última canción en la misma posición, en pausa */
    private fun restaurar() {
        val c = contexto ?: return
        val p = player ?: return
        val prefs = c.getSharedPreferences("reproductor", Context.MODE_PRIVATE)
        repetir = prefs.getInt("repetir", 0)
        aleatorio = prefs.getBoolean("aleatorio", false)
        val i = prefs.getInt("indice", -1)
        val posicion = prefs.getLong("posicion", 0L)
        if (i < 0 || i >= Biblioteca.pistas.size) return
        val pista = Biblioteca.pistas[i]
        val archivo = pista.archivo(c)
        if (!archivo.exists()) return

        indice = i
        val item = MediaItem.Builder()
            .setUri(Uri.fromFile(archivo))
            .setMediaMetadata(datos(c, pista))
            .build()
        p.setMediaItem(item)
        p.prepare()
        p.seekTo(posicion)
        p.pause()
    }

    /** Pide el foco de audio. Devuelve false si el sistema no lo concede. */
    private fun pedirFoco(): Boolean {
        val am = audio ?: return true
        if (foco == null) {
            foco = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAcceptsDelayedFocusGain(true)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(cambiosFoco)
                .build()
        }
        val r = am.requestAudioFocus(foco!!)
        return r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
            r == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
    }

    private fun soltarFoco() {
        val am = audio ?: return
        foco?.let { am.abandonAudioFocusRequest(it) }
    }

    private fun alTerminar() {
        if (repetir == 2) {
            player?.seekTo(0)
            player?.play()
        } else {
            siguiente(automatico = true)
        }
    }

    fun reproducir(i: Int): Boolean {
        val p = player ?: return false
        val c = contexto ?: return false
        if (i < 0 || i >= Biblioteca.pistas.size) return false
        val pista = Biblioteca.pistas[i]
        val archivo = pista.archivo(c)
        if (!archivo.exists()) return false

        indice = i
        val item = MediaItem.Builder()
            .setUri(Uri.fromFile(archivo))
            .setMediaMetadata(datos(c, pista))
            .build()
        p.setMediaItem(item)
        p.prepare()
        pausadoPorFoco = false
        if (pedirFoco()) p.play()
        notificar()
        return true
    }

    fun playPausa() {
        val p = player ?: return
        pausadoPorFoco = false
        if (p.mediaItemCount == 0) {
            if (Biblioteca.pistas.isNotEmpty()) reproducir(if (indice >= 0) indice else 0)
        } else if (p.isPlaying) {
            p.pause()
        } else {
            if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
            if (pedirFoco()) p.play()
        }
        notificar()
    }

    fun siguiente(automatico: Boolean = false) {
        val n = Biblioteca.pistas.size
        if (n == 0) return
        if (aleatorio && n > 1) {
            var r: Int
            do {
                r = (0 until n).random()
            } while (r == indice)
            reproducir(r)
            return
        }
        var nuevo = indice + 1
        if (nuevo >= n) {
            if (automatico && repetir != 1) {
                player?.pause()
                notificar()
                return
            }
            nuevo = 0
        }
        reproducir(nuevo)
    }

    fun anterior() {
        val p = player ?: return
        if (Biblioteca.pistas.isEmpty()) return
        if (p.currentPosition > 3000 || indice <= 0) p.seekTo(0)
        else reproducir(indice - 1)
        notificar()
    }

    fun seek(segundos: Double) {
        player?.seekTo((segundos * 1000).toLong())
        notificar()
    }

    fun detener() {
        pausadoPorFoco = false
        player?.stop()
        player?.clearMediaItems()
        soltarFoco()
        indice = -1
        notificar()
    }

    fun borrar(id: String) {
        val c = contexto ?: return
        val idx = Biblioteca.pistas.indexOfFirst { it.id == id }
        if (idx < 0) return
        if (idx == indice) detener()
        else if (idx < indice) indice--
        Biblioteca.borrar(c, id)
        File(File(c.filesDir, "covers"), "$id.jpg").delete()
    }

    fun limpiar() {
        val c = contexto ?: return
        detener()
        Biblioteca.limpiar(c)
        File(c.filesDir, "covers").listFiles()?.forEach { it.delete() }
    }

    fun mover(desde: Int, hasta: Int) {
        val c = contexto ?: return
        val n = Biblioteca.pistas.size
        if (desde !in 0 until n || hasta !in 0 until n || desde == hasta) return
        // La canción que suena sigue marcada aunque se mueva otra
        if (indice == desde) indice = hasta
        else if (desde < indice && hasta >= indice) indice--
        else if (desde > indice && hasta <= indice) indice++
        Biblioteca.mover(c, desde, hasta)
        notificar()
    }

    fun estado(): JSONObject {
        val p = player
        val pista = Biblioteca.pistas.getOrNull(indice)
        val d = p?.duration ?: -1L
        val o = JSONObject()
        o.put("playing", p?.isPlaying ?: false)
        o.put("index", indice)
        o.put("position", (p?.currentPosition ?: 0L) / 1000.0)
        o.put("duration", if (d > 0) d / 1000.0 else 0.0)
        o.put("repeat", repetir)
        o.put("shuffle", aleatorio)
        o.put("nombre", pista?.nombre ?: JSONObject.NULL)
        o.put("info", pista?.toJson() ?: JSONObject.NULL)
        return o
    }
}
