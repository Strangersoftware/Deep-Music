package com.deepmusic.app

import android.content.Context
import android.os.Bundle
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList

/** Notificación de reproducción estándar de Media3 (con play, pausa, siguiente y anterior). */
class AvisoProvider(ctx: Context) : MediaNotification.Provider {

    private val base = DefaultMediaNotificationProvider.Builder(ctx).build()

    override fun createNotification(
        mediaSession: MediaSession,
        customLayout: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback
    ): MediaNotification = base.createNotification(
        mediaSession, customLayout, actionFactory, onNotificationChangedCallback
    )

    override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
        base.getNotificationChannelInfo()

    override fun handleCustomCommand(
        session: MediaSession,
        action: String,
        extras: Bundle
    ): Boolean = base.handleCustomCommand(session, action, extras)
}
