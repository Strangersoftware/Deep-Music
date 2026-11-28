package com.deepmusic.app

import android.app.Notification
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList

/**
 * Notificación de reproducción. Usa la notificación estándar de Media3 y,
 * en Android 16 o más reciente, la marca como actualización en vivo para la Now Bar.
 */
class AvisoProvider(private val ctx: Context) : MediaNotification.Provider {

    private val base = DefaultMediaNotificationProvider.Builder(ctx).build()

    override fun createNotification(
        mediaSession: MediaSession,
        customLayout: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback
    ): MediaNotification {
        val mn = base.createNotification(
            mediaSession, customLayout, actionFactory, onNotificationChangedCallback
        )
        if (Build.VERSION.SDK_INT < 36) return mn

        val titulo = mediaSession.player.mediaMetadata.title?.toString().orEmpty()
        val notificacion = Notification.Builder.recoverBuilder(ctx, mn.notification)
            .setRequestPromotedOngoing(true)
            .setShortCriticalText(titulo.take(8).ifEmpty { "Deep Music" })
            .build()
        return MediaNotification(mn.notificationId, notificacion)
    }

    override fun handleCustomCommand(
        session: MediaSession,
        action: String,
        extras: Bundle
    ): Boolean = base.handleCustomCommand(session, action, extras)
}
