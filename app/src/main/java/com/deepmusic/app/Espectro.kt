package com.deepmusic.app

import android.os.Handler
import android.os.Looper

/**
 * Envía a la pantalla las 20 bandas reales del audio (medidas por AnalizadorAudio) unas 30 veces por segundo.
 * Solo trabaja mientras la página muestra el ecualizador, la app está visible y hay música sonando.
 */
object Espectro {
    /** true mientras el ecualizador está visible en la pantalla */
    @Volatile var activo = false

    /** true mientras la app está en primer plano */
    @Volatile var visible = false

    /** Recibe las 20 bandas (0-255) */
    var alEnviar: ((IntArray) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())

    private val ciclo = object : Runnable {
        override fun run() {
            val p = Reproductor.player
            val medir = activo && visible && p != null && p.isPlaying
            AnalizadorAudio.activo = medir
            if (medir) alEnviar?.invoke(AnalizadorAudio.bandas)
            main.postDelayed(this, if (medir) 33L else 250L)
        }
    }

    /** Arranca el bucle (una sola vez, al abrir la app) */
    fun iniciar() {
        main.post(ciclo)
    }
}
