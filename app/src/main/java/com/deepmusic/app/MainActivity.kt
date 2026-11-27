package com.deepmusic.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONArray
import org.json.JSONObject

/** Pantalla: muestra la interfaz (index.html) y envía órdenes al reproductor nativo. */
class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private val main = Handler(Looper.getMainLooper())

    private val elegirArchivos = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            Thread {
                val nuevas = Biblioteca.copiar(this, uris)
                main.post {
                    Biblioteca.incorporar(this, nuevas)
                    enviarBiblioteca()
                }
            }.start()
        }
    }

    private val pedirNotificaciones = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    /** Envía el estado a la pantalla cada cuarto de segundo mientras la app está visible */
    private val latido = object : Runnable {
        override fun run() {
            enviarEstado()
            main.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Biblioteca.cargar(this)
        startService(Intent(this, PlaybackService::class.java))
        if (Build.VERSION.SDK_INT >= 33) {
            pedirNotificaciones.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        web = WebView(this)
        setContentView(web)
        configurarWeb()
        web.loadUrl("file:///android_asset/index.html")
        Reproductor.alCambiar = { enviarEstado() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configurarWeb() {
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.webViewClient = WebViewClient()
        web.addJavascriptInterface(Puente(), "Android")
    }

    override fun onStart() {
        super.onStart()
        main.post(latido)
    }

    override fun onStop() {
        main.removeCallbacks(latido)
        super.onStop()
    }

    private fun enviarEstado() {
        web.evaluateJavascript(
            "if (window.onNativeState) onNativeState(${Reproductor.estado()});",
            null
        )
    }

    private fun enviarBiblioteca() {
        val arr = JSONArray()
        Biblioteca.pistas.forEach { arr.put(it.toJson()) }
        val o = JSONObject()
            .put("pistas", arr)
            .put("indice", Reproductor.indice)
        web.evaluateJavascript("if (window.onLibrary) onLibrary($o);", null)
    }

    /** Funciones que llama la página. Llegan desde otro hilo, así que se pasan al principal. */
    inner class Puente {
        @JavascriptInterface
        fun cargar() {
            main.post {
                enviarBiblioteca()
                enviarEstado()
            }
        }

        @JavascriptInterface
        fun agregar() {
            main.post { elegirArchivos.launch(arrayOf("audio/*")) }
        }

        @JavascriptInterface
        fun reproducir(i: Int) {
            main.post { Reproductor.reproducir(i) }
        }

        @JavascriptInterface
        fun playPausa() {
            main.post { Reproductor.playPausa() }
        }

        @JavascriptInterface
        fun siguiente() {
            main.post { Reproductor.siguiente() }
        }

        @JavascriptInterface
        fun anterior() {
            main.post { Reproductor.anterior() }
        }

        @JavascriptInterface
        fun seek(segundos: Double) {
            main.post { Reproductor.seek(segundos) }
        }

        @JavascriptInterface
        fun setRepetir(modo: Int) {
            main.post {
                Reproductor.repetir = modo
                Reproductor.notificar()
            }
        }

        @JavascriptInterface
        fun setAleatorio(activo: Boolean) {
            main.post {
                Reproductor.aleatorio = activo
                Reproductor.notificar()
            }
        }

        @JavascriptInterface
        fun borrar(id: String) {
            main.post {
                Reproductor.borrar(id)
                enviarBiblioteca()
            }
        }

        @JavascriptInterface
        fun limpiar() {
            main.post {
                Reproductor.limpiar()
                enviarBiblioteca()
            }
        }

        @JavascriptInterface
        fun mover(desde: Int, hasta: Int) {
            main.post {
                Reproductor.mover(desde, hasta)
                enviarBiblioteca()
            }
        }
    }
}
