package com.deepmusic.app

import android.content.ComponentName
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken

/** Servicio en primer plano: la música sigue sonando con la app en segundo plano o cerrada. */
class PlaybackService : MediaSessionService() {

    private var sesion: MediaSession? = null
    private var controlador: MediaController? = null

    override fun onCreate() {
        super.onCreate()
        // Carga la lista aunque la pantalla no esté abierta (por ejemplo, si Android reinició el servicio)
        Biblioteca.cargar(this)

        // El reproductor se crea una sola vez y se conserva aunque el servicio se detenga
        if (Reproductor.player == null) {
            val p = ExoPlayer.Builder(this)
                .setHandleAudioBecomingNoisy(true)
                .build()
            // El foco de audio lo maneja Reproductor, no ExoPlayer
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                false
            )
            Reproductor.iniciar(p, this)
        }
        sesion = MediaSession.Builder(this, Reproductor.envoltorio!!).build()

        // Un controlador propio conectado a la sesión hace que Android mantenga
        // el servicio en primer plano y muestre la notificación de reproducción
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val futuro = MediaController.Builder(this, token).buildAsync()
        futuro.addListener({ controlador = futuro.get() }, ContextCompat.getMainExecutor(this))
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = sesion

    override fun onDestroy() {
        controlador?.release()
        controlador = null
        sesion?.release()
        sesion = null
        super.onDestroy()
    }
}
