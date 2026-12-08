package com.deepmusic.app

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Mide el audio que va hacia la bocina (el mismo sonido que escuchas) y deja 20 bandas 0-255
 * en escala logarítmica de 40 Hz a 16 kHz, como el analizador de la versión web.
 * No cambia el sonido: solo copia lo que pasa. Solo calcula mientras el ecualizador está visible.
 */
class AnalizadorAudio : BaseAudioProcessor() {

    companion object {
        /** true mientras el ecualizador se ve en la pantalla */
        @Volatile var activo = false

        /** Últimas 20 bandas (0-255) */
        @Volatile var bandas = IntArray(20)

        private const val N = 1024
        private const val BANDAS = 20
        private const val FRECUENCIA_MIN = 40.0
        private const val FRECUENCIA_MAX = 16000.0
    }

    private val ventana = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / (N - 1)) }
    private val re = DoubleArray(N)
    private val im = DoubleArray(N)
    private val muestras = DoubleArray(N)
    private var pos = 0
    private var nuevas = 0
    private var canales = 2
    private var frecHz = 44100.0
    private var flotante = false

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            // Formato que no se puede medir: pasa sin analizar
            return AudioProcessor.AudioFormat.NOT_SET
        }
        canales = max(1, inputAudioFormat.channelCount)
        frecHz = inputAudioFormat.sampleRate.toDouble()
        flotante = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inicio = inputBuffer.position()
        val limite = inputBuffer.limit()
        if (activo && limite > inicio) analizar(inputBuffer.duplicate().order(ByteOrder.nativeOrder()), inicio, limite)
        // Lo que entra sale igual: el sonido no cambia
        val salida = replaceOutputBuffer(limite - inicio)
        salida.put(inputBuffer)
        salida.flip()
    }

    private fun analizar(buf: ByteBuffer, inicio: Int, limite: Int) {
        val bytesMuestra = if (flotante) 4 else 2
        val paso = bytesMuestra * canales
        var p = inicio
        while (p + paso <= limite) {
            var suma = 0.0
            for (c in 0 until canales) {
                val q = p + c * bytesMuestra
                suma += if (flotante) buf.getFloat(q).toDouble() else buf.getShort(q) / 32768.0
            }
            muestras[pos] = suma / canales
            pos = (pos + 1) % N
            nuevas++
            if (nuevas >= N / 2) {
                nuevas = 0
                calcular()
            }
            p += paso
        }
    }

    private fun calcular() {
        // Las muestras más antiguas están en la posición siguiente al último escrito
        for (i in 0 until N) {
            re[i] = muestras[(pos + i) % N] * ventana[i]
            im[i] = 0.0
        }
        fft(re, im)
        val binHz = frecHz / N
        val razon = FRECUENCIA_MAX / FRECUENCIA_MIN
        val salida = IntArray(BANDAS)
        for (k in 0 until BANDAS) {
            val f1 = FRECUENCIA_MIN * razon.pow(k.toDouble() / BANDAS)
            val f2 = FRECUENCIA_MIN * razon.pow((k + 1).toDouble() / BANDAS)
            val a = max(1, floor(f1 / binHz).toInt())
            val b = min(N / 2, max(a + 1, ceil(f2 / binHz).toInt()))
            var m = 0.0
            for (i in a until b) {
                val mag = hypot(re[i], im[i]) * 2.0 / N
                if (mag > m) m = mag
            }
            val db = 20 * log10(m + 1e-9)
            salida[k] = ((db + 100) / 70 * 255).coerceIn(0.0, 255.0).toInt()
        }
        bandas = salida
    }

    /** FFT iterativa de base 2 (tamaño N) */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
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
                    val a = i + k
                    val b = a + len / 2
                    val vr = re[b] * cr - im[b] * ci
                    val vi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - vr
                    im[b] = im[a] - vi
                    re[a] += vr
                    im[a] += vi
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}

/** Renderizador de ExoPlayer que pasa el audio por el analizador antes de la bocina */
class FabricaRender(contexto: Context, private val analizador: AnalizadorAudio) : DefaultRenderersFactory(contexto) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
        return DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessorChain(DefaultAudioSink.DefaultAudioProcessorChain(analizador))
            .build()
    }
}
