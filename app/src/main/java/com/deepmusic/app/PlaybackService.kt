package com.deepmusic.app

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/** Servicio en primer plano: la música sigue sonando con la app en segundo plano o cerrada. */
class PlaybackService : MediaSessionService() {

    private var sesion: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        // El reproductor se crea una sola vez y se conserva aunque el servicio se detenga
        if (Reproductor.player == null) {
            val p = ExoPlayer.Builder(this)
                .setHandleAudioBecomingNoisy(true)
                .build()
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            Reproductor.iniciar(p, this)
        }
        sesion = MediaSession.Builder(this, Reproductor.player!!).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = sesion

    override fun onDestroy() {
        sesion?.release()
        sesion = null
        super.onDestroy()
    }
}
