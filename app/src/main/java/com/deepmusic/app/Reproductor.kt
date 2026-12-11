package com.deepmusic.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.core.content.ContextCompat
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Reproductor y cola de reproducción.
 * La biblioteca (Biblioteca.pistas) es la colección completa; la cola (cola) es lo que suena, en orden.
 */
object Reproductor {
    var player: ExoPlayer? = null

    /** Reproductor que ve la sesión y la notificación. Incluye siguiente y anterior de la cola. */
    var envoltorio: Player? = null

    private var contexto: Context? = null
    private var audio: AudioManager? = null
    private var foco: AudioFocusRequest? = null
    private var pausadoPorFoco = false
    private var caratulaBytes: ByteArray? = null

    /** Canción de la cola que suena; -1 si no hay ninguna */
    var indice = -1
    var repetir = 0          // 0 = apagado, 1 = todas, 2 = una
    /** Modo aleatorio; al cambiarlo se empieza a contar de nuevo qué canciones ya sonaron */
    var aleatorio = false
        set(valor) {
            field = valor
            sonadas.clear()
        }

    /** Ids de las canciones de la cola que ya sonaron en modo aleatorio */
    private val sonadas = mutableSetOf<String>()

    /** Canciones que se van a escuchar, en orden. Son las mismas de la biblioteca (mismos ids). */
    val cola = mutableListOf<Pista>()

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
                // Otra app tomó el audio de forma permanente: se pausa y se suelta el foco.
                // Al tocar Play de nuevo, la app vuelve a pedirlo.
                pausadoPorFoco = false
                if (p.isPlaying) p.pause()
                soltarFoco()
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

            override fun hasNextMediaItem(): Boolean = cola.size > 1
            override fun hasPreviousMediaItem(): Boolean = cola.size > 1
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

    /**
     * Android 17 solo deja sonar el audio si el servicio está en primer plano.
     * Se arranca al tocar Play desde la app, que es cuando el sistema lo permite.
     */
    private fun arrancarServicio() {
        // Ya está en primer plano: no volver a arrancarlo (cada canción lo llamaba y recargaba la notificación)
        if (PlaybackService.enPrimerPlano) return
        val c = contexto ?: return
        try {
            ContextCompat.startForegroundService(
                c,
                Intent(c, PlaybackService::class.java).putExtra(PlaybackService.EXTRA_PRIMER_PLANO, true)
            )
        } catch (e: Exception) {
            // Android no permitió arrancarlo en este momento
        }
    }

    /** Título, artista y álbum vienen de la biblioteca; la carátula de su caché */
    private fun datos(c: Context, pista: Pista): MediaMetadata {
        val caratula = Biblioteca.caratula(c, pista)
        // Si la canción no tiene carátula se usa el icono de la app
        val bytes: ByteArray? = caratula?.readBytes() ?: run {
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
            .setArtist(pista.artista.ifBlank { "Deep Music" })
            .setAlbumTitle(pista.album.ifBlank { "Mi biblioteca" })
            .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            .build()
    }

    /** Guarda la cola, la canción que suena, la posición y los modos para recuperarlos */
    private fun guardarEstado() {
        val c = contexto ?: return
        val p = player ?: return
        val ids = JSONArray()
        cola.forEach { ids.put(it.id) }
        c.getSharedPreferences("reproductor", Context.MODE_PRIVATE).edit()
            .putString("cola", ids.toString())
            .putInt("indice", indice)
            .putLong("posicion", p.currentPosition)
            .putInt("repetir", repetir)
            .putBoolean("aleatorio", aleatorio)
            .apply()
    }

    /** Vuelve a cargar la cola y la última canción en la misma posición, en pausa */
    private fun restaurar() {
        val c = contexto ?: return
        val p = player ?: return
        val prefs = c.getSharedPreferences("reproductor", Context.MODE_PRIVATE)
        repetir = prefs.getInt("repetir", 0)
        aleatorio = prefs.getBoolean("aleatorio", false)

        cola.clear()
        try {
            val ids = JSONArray(prefs.getString("cola", "[]") ?: "[]")
            for (k in 0 until ids.length()) {
                val id = ids.getString(k)
                Biblioteca.pistas.firstOrNull { it.id == id }?.let { cola.add(it) }
            }
        } catch (e: Exception) {
            cola.clear()
        }

        val i = prefs.getInt("indice", -1)
        val posicion = prefs.getLong("posicion", 0L)
        if (i !in cola.indices) return

        indice = i
        val pista = cola[i]
        val item = MediaItem.Builder()
            .setUri(pista.uriReproduccion(c))
            .setMediaMetadata(datos(c, pista))
            .build()
        p.setMediaItem(item)
        p.prepare()
        p.seekTo(posicion)
        p.pause()
    }

    /** Pide el foco de audio. Si otra app lo tiene, no bloquea la reproducción. */
    private fun pedirFoco() {
        val am = audio ?: return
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
        am.requestAudioFocus(foco!!)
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

    /** Reproduce la canción de la cola en la posición i */
    fun reproducir(i: Int): Boolean {
        val p = player ?: return false
        val c = contexto ?: return false
        if (i !in cola.indices) return false
        val pista = cola[i]

        indice = i
        sonadas.add(pista.id)
        val item = MediaItem.Builder()
            .setUri(pista.uriReproduccion(c))
            .setMediaMetadata(datos(c, pista))
            .build()
        p.setMediaItem(item)
        p.prepare()
        pausadoPorFoco = false
        arrancarServicio()
        pedirFoco()
        p.play()
        notificar()
        return true
    }

    /** Play y pausa desde la pantalla, la notificación o los auriculares */
    fun playPausa() {
        val p = player ?: return
        pausadoPorFoco = false
        if (p.mediaItemCount == 0) {
            if (cola.isNotEmpty()) reproducir(if (indice >= 0) indice else 0)
            return
        }
        if (p.isPlaying) {
            p.pause()
        } else {
            if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
            // El usuario pidió reproducir: se toca el foco, pero se reproduce aunque otra app lo tenga
            arrancarServicio()
            pedirFoco()
            p.play()
        }
        notificar()
    }

    fun siguiente(automatico: Boolean = false) {
        val n = cola.size
        if (n == 0) return
        if (aleatorio && n > 1) {
            // Solo las canciones que aún no sonaron; cuando ya sonaron todas, se detiene
            val libres = cola.indices.filter { cola[it].id !in sonadas }
            if (libres.isEmpty()) {
                player?.pause()
                notificar()
                return
            }
            reproducir(libres.random())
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
        if (cola.isEmpty()) return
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
        sonadas.clear()
        notificar()
    }

    /**
     * Agrega canciones al final de la cola. Si reemplazar es true, antes vacía la cola
     * y detiene lo que suena.
     */
    fun agregarACola(nuevas: List<Pista>, reemplazar: Boolean) {
        if (reemplazar) {
            detener()
            cola.clear()
        }
        cola.addAll(nuevas)
        notificar()
    }

    /** Igual que agregarACola, pero con los ids de la biblioteca (lo que envía la pantalla) */
    fun agregarAColaPorIds(ids: List<String>, reemplazar: Boolean) {
        val nuevas = ids.mapNotNull { id -> Biblioteca.pistas.firstOrNull { it.id == id } }
        agregarACola(nuevas, reemplazar)
    }

    /** Quita una canción de la cola. La biblioteca y el archivo no cambian. */
    fun quitarDeCola(pos: Int) {
        if (pos !in cola.indices) return
        if (pos == indice) detener()
        else if (pos < indice) indice--
        cola.removeAt(pos)
        notificar()
    }

    /** Cambia de lugar una canción de la cola, manteniendo marcada la que suena */
    fun moverEnCola(desde: Int, hasta: Int) {
        val n = cola.size
        if (desde !in 0 until n || hasta !in 0 until n || desde == hasta) return
        if (indice == desde) indice = hasta
        else if (desde < indice && hasta >= indice) indice--
        else if (desde > indice && hasta <= indice) indice++
        val p = cola.removeAt(desde)
        cola.add(hasta, p)
        notificar()
    }

    /** Vacía la cola y detiene la reproducción. La biblioteca no cambia. */
    fun limpiarCola() {
        detener()
        cola.clear()
        notificar()
    }

    /** Quita canciones de la cola y de la biblioteca. Los archivos del celular no se borran. */
    fun quitarDeBiblioteca(ids: List<String>) {
        val c = contexto ?: return
        val conjunto = ids.toSet()
        val sonaQuitada = cola.getOrNull(indice)?.id?.let { it in conjunto } ?: false
        if (sonaQuitada) detener()
        val actual = cola.getOrNull(indice)
        cola.removeAll { it.id in conjunto }
        indice = if (actual == null) -1 else cola.indexOf(actual)
        Biblioteca.quitar(c, conjunto)
        notificar()
    }

    fun estado(): JSONObject {
        val p = player
        val pista = cola.getOrNull(indice)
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
        o.put("colaTamano", cola.size)
        return o
    }
}
