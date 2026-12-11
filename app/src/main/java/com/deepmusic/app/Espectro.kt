package com.deepmusic.app

import android.os.Handler
import android.os.Looper

/**
 * Espectro real de lo que suena. El analizador (AnalizadorAudio) va dentro del reproductor
 * y calcula las 20 bandas; aquí solo se envían a la pantalla mientras el ecualizador está visible.
 */
object Espectro {
    /** Analizador que se conecta al reproductor en PlaybackService */
    val analizador = AnalizadorAudio()

    /** true mientras el ecualizador está visible en la pantalla */
    @Volatile var activo = false

    /** true mientras la app está en primer plano; en segundo plano no se mide nada */
    @Volatile var visible = false

    /** Recibe las 20 bandas (0-255) */
    var alEnviar: ((IntArray) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())

    private val ciclo = object : Runnable {
        override fun run() {
            var espera = 250L
            val p = Reproductor.player
            val medir = activo && visible && p != null && p.isPlaying
            analizador.medir = medir
            if (medir) {
                espera = 50L
                if (analizador.recibiendo) alEnviar?.invoke(analizador.bandas)
            }
            main.postDelayed(this, espera)
        }
    }

    /** Arranca el bucle (una sola vez, al abrir la app) */
    fun iniciar() {
        main.post(ciclo)
    }
}
