package com.deepmusic.app

import android.app.NotificationChannel
import android.app.PendingIntent
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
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

    companion object {
        /** Extra que se envía al tocar Play desde la app visible */
        const val EXTRA_PRIMER_PLANO = "primerPlano"

        /** Mismo id que usa Media3 para su notificación: la reemplaza en vez de duplicarla */
        const val ID_NOTIFICACION = 1001

        /** true mientras el servicio ya está en primer plano: no se vuelve a mostrar la notificación genérica */
        @Volatile var enPrimerPlano = false
        const val CANAL = "reproduccion"
    }

    override fun onCreate() {
        super.onCreate()
        crearCanal()

        // Carga la lista aunque la pantalla no esté abierta (por ejemplo, si Android reinició el servicio)
        Biblioteca.cargar(this)

        // El reproductor se crea una sola vez y se conserva aunque el servicio se detenga
        if (Reproductor.player == null) {
            // El analizador mide el audio que sale hacia la bocina para el ecualizador
            val p = ExoPlayer.Builder(this)
                .setRenderersFactory(FabricaRender(this, AnalizadorAudio()))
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
        // Tocar la notificación o la barra de ahora abre la app
        sesion = MediaSession.Builder(this, Reproductor.envoltorio!!)
            .setSessionActivity(abrirApp())
            .build()

        // Un controlador propio conectado a la sesión hace que Android mantenga
        // el servicio en primer plano y muestre la notificación de reproducción
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val futuro = MediaController.Builder(this, token).buildAsync()
        futuro.addListener({ controlador = futuro.get() }, ContextCompat.getMainExecutor(this))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android 17 solo deja sonar el audio con el servicio en primer plano.
        // Si se arrancó con startForegroundService hay que mostrar una notificación en menos de 5 segundos.
        if (intent?.getBooleanExtra(EXTRA_PRIMER_PLANO, false) == true) {
            val aviso = NotificationCompat.Builder(this, CANAL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Deep Music")
                .setContentText("Reproduciendo")
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setContentIntent(abrirApp())
                .setOngoing(true)
                .build()
            if (!enPrimerPlano) {
                ServiceCompat.startForeground(
                    this,
                    ID_NOTIFICACION,
                    aviso,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
                enPrimerPlano = true
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    /** Abre la pantalla principal al tocar la notificación */
    private fun abrirApp(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun crearCanal() {
        if (Build.VERSION.SDK_INT >= 26) {
            val canal = NotificationChannel(CANAL, "Reproducción", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(canal)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = sesion

    override fun onDestroy() {
        enPrimerPlano = false
        controlador?.release()
        controlador = null
        sesion?.release()
        sesion = null
        super.onDestroy()
    }
}
