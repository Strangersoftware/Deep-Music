package com.deepmusic.app

import android.media.audiofx.DynamicsProcessing
import android.os.Build

/**
 * XBS: el mismo preajuste de graves de la versión web (ganancia previa, cinco bandas y compresor),
 * aplicado con DynamicsProcessing sobre la sesión de audio del reproductor.
 * Requiere Android 9 (API 28) o superior; en versiones anteriores el botón cambia pero no suena distinto.
 */
object Graves {
    private class Preajuste(val previo: Float, val bandas: FloatArray, val umbral: Float, val razon: Float)

    /** Niveles: OFF, +1, +2, +3, CASTOR (igual que PRESETS_XBS de la página) */
    private val PREAJUSTES = listOf(
        Preajuste(0f, floatArrayOf(0f, 0f, 0f, 0f, 0f), 0f, 1f),
        Preajuste(-2f, floatArrayOf(2f, 0f, 0f, 0f, 0f), -8f, 2f),
        Preajuste(-4f, floatArrayOf(4f, 1.5f, 0f, 0f, 0f), -8f, 2.5f),
        Preajuste(-6f, floatArrayOf(6f, 2.5f, 0f, 0f, 0f), -10f, 3f),
        Preajuste(-6f, floatArrayOf(5f, 0f, -1.5f, 3f, 2f), -10f, 3f)
    )

    /** Frecuencias de las cinco bandas: estante grave 100 Hz, 60 Hz, 220 Hz, presencia 3 kHz, estante agudo 8 kHz */
    private val FRECUENCIAS = floatArrayOf(100f, 60f, 220f, 3000f, 8000f)

    private var efecto: DynamicsProcessing? = null
    private var sesion = -1

    /** Nivel actual (0 = apagado) */
    var nivel = 0
        private set

    fun niveles(): Int = PREAJUSTES.size

    /** Aplica el nivel sobre la sesión de audio. Se llama también al cambiar de nivel. */
    fun aplicar(sesionAudio: Int, nuevoNivel: Int) {
        nivel = nuevoNivel.coerceIn(0, PREAJUSTES.size - 1)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        try {
            if (efecto == null || sesion != sesionAudio) {
                efecto?.release()
                val config = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    2,      // canales (estéreo)
                    true, 5,    // ecualizador previo con 5 bandas
                    true, 1,    // compresor con 1 banda de rango completo
                    false, 0,   // sin ecualizador posterior
                    false       // sin limitador
                ).build()
                efecto = DynamicsProcessing(0, sesionAudio, config)
                sesion = sesionAudio
            }
            val fx = efecto ?: return
            val p = PREAJUSTES[nivel]
            fx.setEnabled(nivel > 0)
            fx.setInputGainAllChannelsTo(p.previo)
            for (b in 0 until 5) {
                fx.setPreEqBandAllChannelsTo(b, DynamicsProcessing.EqBand(true, FRECUENCIAS[b], p.bandas[b]))
            }
            fx.setMbcBandAllChannelsTo(
                0,
                DynamicsProcessing.MbcBand(
                    true, 20000f,
                    5f, 150f,       // ataque y liberación en ms
                    p.razon, p.umbral, 6f,
                    -90f, 1f, 0f, 0f
                )
            )
        } catch (e: Exception) {
            // El dispositivo no permite este efecto: se sigue sin graves extra
            efecto?.release()
            efecto = null
        }
    }
}
