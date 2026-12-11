package com.deepmusic.app

import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.Looper
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Espectro real de lo que suena, con Visualizer sobre la sesión del reproductor.
 * Calcula 20 bandas en escala logarítmica (40 Hz a 16 kHz, como la versión web) y las entrega en valores 0-255.
 * Solo trabaja mientras la página muestra el ecualizador y hay música sonando.
 * Si el dispositivo no deja usar Visualizer, no envía nada y la página muestra sus barras animadas.
 */
object Espectro {
    /** true mientras el ecualizador está visible en la pantalla */
    @Volatile var activo = false

    /** true mientras la app está en primer plano; en segundo plano no se mide nada */
    @Volatile var visible = false

    /** Recibe las 20 bandas (0-255) */
    var alEnviar: ((IntArray) -> Unit)? = null

    /** Recibe un mensaje de diagnóstico cada vez que cambia el estado de Visualizer */
    var alEstado: ((String) -> Unit)? = null

    private const val BANDAS = 20
    private const val FRECUENCIA_MIN = 40.0
    private const val FRECUENCIA_MAX = 16000.0
    private const val ESPERA_FALLO_MS = 5000L

    private val main = Handler(Looper.getMainLooper())
    private var vis: Visualizer? = null
    private var sesionVis = -1
    private var proximoIntento = 0L
    private var reportado = ""
    private var cerosSeguidos = 0
    private var conDatos = false

    private val ciclo = object : Runnable {
        override fun run() {
            var espera = 250L
            val p = Reproductor.player
            if (activo && visible && p != null && p.isPlaying) {
                espera = 50L
                asegurar(p.audioSessionId)
                leer()
            } else {
                soltar()
            }
            main.postDelayed(this, espera)
        }
    }

    /** Arranca el bucle (una sola vez, al abrir la app) */
    fun iniciar() {
        main.post(ciclo)
    }

    private fun asegurar(sesion: Int) {
        if (vis != null && sesionVis == sesion) return
        if (System.currentTimeMillis() < proximoIntento) return
        soltar()
        try {
            val nuevo = Visualizer(sesion)
            nuevo.setCaptureSize(Visualizer.getCaptureSizeRange()[1])
            nuevo.setEnabled(true)
            vis = nuevo
            sesionVis = sesion
            cerosSeguidos = 0
            conDatos = false
            informar("Visualizer activo (sesión $sesion)")
        } catch (e: Exception) {
            // Sin acceso a Visualizer en este dispositivo: se vuelve a intentar más tarde
            informar("Visualizer falla: ${e.javaClass.simpleName} ${e.message}")
            vis = null
            proximoIntento = System.currentTimeMillis() + ESPERA_FALLO_MS
        }
    }

    private fun leer() {
        val v = vis ?: return
        try {
            val n = v.captureSize
            val fft = ByteArray(n)
            val estado = v.getFft(fft)
            if (estado != Visualizer.SUCCESS) {
                informar("getFft devuelve código $estado")
                return
            }
            if (fft.any { it.toInt() != 0 }) {
                cerosSeguidos = 0
                if (!conDatos) {
                    conDatos = true
                    informar("Visualizer entrega datos reales")
                }
            } else if (++cerosSeguidos == 40) {
                informar("Visualizer activo pero sin datos (todo en cero)")
            }
            // La frecuencia de muestreo llega en milihercios
            val binHz = (v.samplingRate / 1000.0) / n
            val mitad = n / 2
            val salida = IntArray(BANDAS)
            val razon = FRECUENCIA_MAX / FRECUENCIA_MIN
            for (k in 0 until BANDAS) {
                val f1 = FRECUENCIA_MIN * razon.pow(k.toDouble() / BANDAS)
                val f2 = FRECUENCIA_MIN * razon.pow((k + 1).toDouble() / BANDAS)
                val a = max(1, floor(f1 / binHz).toInt())
                val b = min(mitad, max(a + 1, ceil(f2 / binHz).toInt()))
                var m = 0.0
                for (i in a until b) {
                    // Formato de Visualizer: [0] DC, [1] Nyquist, luego pares real/imaginario por bin
                    val re = fft[2 * i].toDouble()
                    val im = fft[2 * i + 1].toDouble()
                    val mag = sqrt(re * re + im * im)
                    if (mag > m) m = mag
                }
                val db = 20 * log10(m / 128.0 + 1e-6)
                salida[k] = ((db + 100) / 70 * 255).coerceIn(0.0, 255.0).toInt()
            }
            alEnviar?.invoke(salida)
        } catch (e: Exception) {
            // lectura fallida en este cuadro: se omite
        }
    }

    /** Avisa de un cambio de estado; solo cuando el mensaje es distinto al anterior */
    private fun informar(msg: String) {
        if (msg == reportado) return
        reportado = msg
        alEstado?.invoke(msg)
    }

    private fun soltar() {
        val v = vis ?: return
        vis = null
        try {
            v.setEnabled(false)
        } catch (e: Exception) {
            // ya estaba apagado
        }
        v.release()
    }
}
