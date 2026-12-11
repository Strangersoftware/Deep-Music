package com.deepmusic.app

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Mira el audio que va al altavoz y calcula 20 bandas en escala logarítmica (40 Hz a 16 kHz).
 * No cambia el audio: copia la entrada tal cual a la salida. Solo lee muestras PCM de 16 bits.
 * Cuando [medir] es false no hace nada, así que no gasta recursos con el ecualizador oculto.
 */
class AnalizadorAudio : BaseAudioProcessor() {

    /** true mientras se miden las bandas (ecualizador visible) */
    @Volatile var medir = false

    /** Bandas 0-255 de la última ventana medida */
    @Volatile var bandas = IntArray(BANDAS)

    /** true cuando ya llegó al menos una ventana de audio medida */
    @Volatile var recibiendo = false

    private var pcm16 = false
    private var canales = 1
    private var frecuencia = 44100
    private var llenas = 0
    private val muestras = DoubleArray(N)
    private val re = DoubleArray(N)
    private val im = DoubleArray(N)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        pcm16 = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT
        canales = max(1, inputAudioFormat.channelCount)
        frecuencia = max(1, inputAudioFormat.sampleRate)
        llenas = 0
        // Se devuelve el mismo formato: el audio pasa sin cambios
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val tam = inputBuffer.remaining()
        if (medir && pcm16 && tam > 0) {
            // Copia de lectura: no mueve la posición del buffer que va a la salida
            val lectura = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val marco = 2 * canales
            while (lectura.remaining() >= marco) {
                muestras[llenas++] = lectura.getShort().toDouble() / 32768.0
                // Del resto de canales se ignora todo menos el primero
                for (c in 1 until canales) lectura.getShort()
                if (llenas == N) {
                    calcular()
                    llenas = 0
                }
            }
        }
        val salida = replaceOutputBuffer(tam)
        salida.put(inputBuffer)
        salida.flip()
    }

    private fun calcular() {
        for (i in 0 until N) {
            re[i] = muestras[i] * (0.5 - 0.5 * cos(2 * PI * i / (N - 1)))
            im[i] = 0.0
        }
        fft(re, im)
        val binHz = frecuencia.toDouble() / N
        val mitad = N / 2
        val salida = IntArray(BANDAS)
        val razon = FRECUENCIA_MAX / FRECUENCIA_MIN
        for (k in 0 until BANDAS) {
            val f1 = FRECUENCIA_MIN * Math.pow(razon, k.toDouble() / BANDAS)
            val f2 = FRECUENCIA_MIN * Math.pow(razon, (k + 1).toDouble() / BANDAS)
            val a = max(1, floor(f1 / binHz).toInt())
            val b = min(mitad, max(a + 1, ceil(f2 / binHz).toInt()))
            var m = 0.0
            for (i in a until b) {
                val mag = sqrt(re[i] * re[i] + im[i] * im[i])
                if (mag > m) m = mag
            }
            // Amplitud aproximada en dB (-60 a 0 dB) llevada a 0-255
            val db = 20 * log10(m * 2.0 / N + 1e-9)
            salida[k] = ((db + 60) / 60 * 255).coerceIn(0.0, 255.0).toInt()
        }
        bandas = salida
        recibiendo = true
    }

    /** FFT iterativa de base 2; el tamaño debe ser potencia de 2 */
    private fun fft(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang)
            val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0
                var ci = 0.0
                for (k in 0 until len / 2) {
                    val p = i + k
                    val q = p + len / 2
                    val vr = real[q] * cr - imag[q] * ci
                    val vi = real[q] * ci + imag[q] * cr
                    real[q] = real[p] - vr
                    imag[q] = imag[p] - vi
                    real[p] += vr
                    imag[p] += vi
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }

    companion object {
        private const val N = 1024
        private const val BANDAS = 20
        private const val FRECUENCIA_MIN = 40.0
        private const val FRECUENCIA_MAX = 16000.0
    }
}
