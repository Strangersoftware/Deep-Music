package com.deepmusic.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.net.Uri
import android.os.Looper
import android.provider.OpenableColumns
import androidx.activity.OnBackPressedCallback
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.FileInputStream

/** Pantalla: muestra la interfaz (index.html) y envía órdenes al reproductor nativo. */
class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private val main = Handler(Looper.getMainLooper())

    /** Permiso para leer la música del celular (distinto según la versión de Android) */
    private val permisoAudio: String
        get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private val pedirAudio = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { concedido ->
        if (concedido) iniciarEscaneo()
    }

    private val pedirNotificaciones = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    /** Selector de carpeta del sistema: no pide permisos, solo da acceso a la carpeta elegida */
    private val elegirCarpeta = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { arbol ->
        if (arbol != null) leerCarpetaParaTocar(arbol)
    }

    private var midiendo = false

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
        Reproductor.alCambiar = {
            enviarEstado()
            enviarCola()
        }
        // El espectro se envía a la pantalla solo mientras se ve el ecualizador
        Espectro.alEnviar = { bandas ->
            web.evaluateJavascript("if (window.onEspectro) onEspectro([${bandas.joinToString(",")}]);", null)
        }
        // Diagnóstico del espectro: un cuadro con el mensaje completo (se puede copiar) hasta que lo cierres
        Espectro.alEstado = { msg ->
            val texto = android.widget.TextView(this).apply {
                text = msg
                setTextIsSelectable(true)
                setPadding(48, 24, 48, 24)
            }
            android.app.AlertDialog.Builder(this)
                .setTitle("Espectro")
                .setView(texto)
                .setPositiveButton("OK", null)
                .show()
        }
        Espectro.iniciar()

        // Botón atrás: primero la página cierra lo que tenga abierto (álbum, lista, colección); si no hay nada, sale de la app
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("(window.atrasAndroid && window.atrasAndroid()) ? 'si' : 'no'") { r ->
                    if (r == "\"si\"") return@evaluateJavascript
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })

        // Solo se escanea si falta el permiso o la biblioteca está vacía; "+" vuelve a escanear
        if (!tienePermisoAudio()) pedirAudio.launch(permisoAudio)
        else if (Biblioteca.pistas.isEmpty()) iniciarEscaneo()
        else medirPendientes()

        manejarIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        manejarIntent(intent)
    }

    /** Abre un archivo de audio que llega desde "Abrir con": lo pone en la cola y lo reproduce */
    private fun manejarIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        reproducirAhora(pistaDesde(uri))
    }

    /** Si el archivo ya está en la biblioteca, usa esa canción; si no, arma una pista temporal con su dirección */
    private fun pistaDesde(uri: Uri): Pista {
        val texto = uri.toString()
        if (texto.startsWith("content://media/external/audio/media/")) {
            val mediaId = uri.lastPathSegment
            Biblioteca.pistas.firstOrNull { it.id == "m$mediaId" }?.let { return it }
        }
        var nombre = uri.lastPathSegment?.substringAfterLast('/') ?: "Audio"
        var tamano = 0L
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    nombre = c.getString(0) ?: nombre
                    tamano = if (c.isNull(1)) 0L else c.getLong(1)
                }
            }
        } catch (e: Exception) {
            // se usan los datos de respaldo
        }
        val pista = Pista(
            id = "x" + Integer.toHexString(texto.hashCode()),
            nombre = nombre.substringBeforeLast('.'),
            tamano = tamano,
            agregado = System.currentTimeMillis(),
            formato = nombre.substringAfterLast('.', "audio").uppercase(),
            sr = null,
            bits = null,
            uri = texto,
            temporal = true
        )
        Biblioteca.agregarTemporal(pista)
        return pista
    }

    /** Espera a que el reproductor esté listo (el servicio puede arrancar después de la pantalla) */
    private fun cuandoHayReproductor(intentos: Int = 0, accion: () -> Unit) {
        if (Reproductor.player != null) accion()
        else if (intentos < 40) main.postDelayed({ cuandoHayReproductor(intentos + 1, accion) }, 250)
    }

    private fun reproducirAhora(pista: Pista) {
        cuandoHayReproductor {
            Reproductor.agregarACola(listOf(pista), true)
            Reproductor.reproducir(0)
            enviarCola()
        }
    }

    /** REPRODUCIR CARPETA: lee la carpeta elegida en un hilo secundario y la pone a sonar sin guardarla */
    private fun leerCarpetaParaTocar(arbol: Uri) {
        avisar("Preparando carpeta…")
        Thread {
            val portadas = HashMap<String, Uri>()
            val pistas = try {
                Carpetas.leer(this, arbol, portadas)
            } catch (e: Exception) {
                emptyList()
            }
            main.post {
                if (pistas.isEmpty()) {
                    avisar("No encontré canciones en esa carpeta")
                    return@post
                }
                Biblioteca.cambiarTemporales(pistas, portadas)
                cuandoHayReproductor {
                    Reproductor.agregarACola(pistas, true)
                    Reproductor.reproducir(0)
                    enviarCola()
                    avisar(if (pistas.size == 1) "Reproduciendo 1 canción de la carpeta" else "Reproduciendo ${pistas.size} canciones de la carpeta")
                }
            }
        }.start()
    }

    private fun avisar(texto: String) {
        web.evaluateJavascript("if (window.onAviso) onAviso(${JSONObject.quote(texto)});", null)
    }

    /** Lee los datos técnicos (frecuencia, bits, canales, tasa) de la biblioteca, en segundo plano y una sola vez por canción */
    private fun medirPendientes() {
        if (midiendo) return
        val pendientes = Biblioteca.pistas.filter { !it.medida }
        if (pendientes.isEmpty()) return
        midiendo = true
        Thread {
            val lote = HashMap<String, Tecnico>()
            for ((k, p) in pendientes.withIndex()) {
                lote[p.id] = Biblioteca.medirTecnico(this, p)
                if (lote.size >= 25 || k == pendientes.size - 1) {
                    val copia = HashMap(lote)
                    lote.clear()
                    main.post {
                        Biblioteca.aplicarTecnico(this, copia)
                        enviarBiblioteca()
                        enviarCola()
                    }
                }
            }
            main.post { midiendo = false }
        }.start()
    }

    private fun tienePermisoAudio(): Boolean =
        ContextCompat.checkSelfPermission(this, permisoAudio) == PackageManager.PERMISSION_GRANTED

    /**
     * Crea la pantalla de nuevo. Se usa cuando Android cierra el proceso del WebView por falta de memoria.
     * El reproductor y la cola siguen vivos en el servicio; la pantalla vuelve a pedirlos al cargar.
     */
    private fun recrearWeb() {
        web.destroy()
        web = WebView(this)
        setContentView(web)
        configurarWeb()
        web.loadUrl("file:///android_asset/index.html")
    }

    private var escaneando = false

    /** Lee la música del celular en un hilo secundario; la lista solo se modifica en el hilo principal */
    private fun iniciarEscaneo() {
        if (escaneando) return
        escaneando = true
        Thread {
            val encontradas = Biblioteca.leerAlmacenamiento(this)
            main.post {
                escaneando = false
                val nuevas = Biblioteca.aplicarEscaneo(this, encontradas)
                enviarBiblioteca()
                enviarCola()
                if (nuevas > 0) {
                    web.evaluateJavascript("if (window.onAviso) onAviso('$nuevas canciones nuevas');", null)
                }
                medirPendientes()
            }
        }.start()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configurarWeb() {
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.webViewClient = object : WebViewClient() {
            /** Las carátulas se sirven desde la app: https://deepmusic.local/c/<id>.jpg */
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                val ruta = url.path ?: return null
                if (url.host != "deepmusic.local") return null

                // Audio de una canción: lo usa la página para dibujar la onda de la cinta (no para reproducirla)
                if (ruta.startsWith("/a/")) {
                    val pista = Biblioteca.buscarPista(ruta.removePrefix("/a/"))
                        ?: return null
                    val flujo = try {
                        this@MainActivity.contentResolver.openInputStream(pista.uriReproduccion(this@MainActivity))
                    } catch (e: Exception) {
                        null
                    }
                    val cabeceras = mapOf("Access-Control-Allow-Origin" to "*")
                    return if (flujo != null) {
                        WebResourceResponse("application/octet-stream", null, 200, "OK", cabeceras, flujo)
                    } else {
                        WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                    }
                }

                if (!ruta.startsWith("/c/")) return null
                val id = ruta.removePrefix("/c/").removeSuffix(".jpg")
                val pista = Biblioteca.buscarPista(id)
                val archivo = pista?.let { Biblioteca.caratula(this@MainActivity, it) }
                return if (archivo != null) {
                    WebResourceResponse("image/jpeg", null, FileInputStream(archivo))
                } else {
                    WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }
            }

            /**
             * Si Android cierra el proceso de la pantalla (por memoria), no se cierra la app:
             * se vuelve a crear la pantalla y el reproductor sigue con su cola.
             */
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                main.post { recrearWeb() }
                return true
            }
        }
        web.addJavascriptInterface(Puente(), "Android")
    }

    override fun onStart() {
        super.onStart()
        Espectro.visible = true
        main.post(latido)
    }

    override fun onStop() {
        main.removeCallbacks(latido)
        Espectro.visible = false
        super.onStop()
    }

    private fun enviarEstado() {
        web.evaluateJavascript(
            "if (window.onNativeState) onNativeState(${Reproductor.estado()});",
            null
        )
    }

    /** Envía las listas de reproducción guardadas en el celular */
    private fun enviarListas() {
        web.evaluateJavascript("if (window.onListas) onListas(${JSONObject.quote(Biblioteca.leerListas(this))});", null)
    }

    /** Envía la biblioteca completa (colección) */
    private fun enviarBiblioteca() {
        val arr = JSONArray()
        Biblioteca.pistas.forEach { p ->
            arr.put(p.toJson().put("caratula", "https://deepmusic.local/c/${p.id}.jpg"))
        }
        web.evaluateJavascript("if (window.onBiblioteca) onBiblioteca({pistas:$arr});", null)
    }

    /** Envía la cola de reproducción y la posición de la canción que suena */
    private fun enviarCola() {
        val arr = JSONArray()
        Reproductor.cola.forEach { p ->
            arr.put(p.toJson().put("caratula", "https://deepmusic.local/c/${p.id}.jpg"))
        }
        web.evaluateJavascript(
            "if (window.onCola) onCola({pistas:$arr, indice:${Reproductor.indice}});",
            null
        )
    }

    /** Funciones que llama la página. Llegan desde otro hilo, así que se pasan al principal. */
    inner class Puente {
        @JavascriptInterface
        fun cargar() {
            main.post {
                enviarBiblioteca()
                enviarCola()
                enviarEstado()
                enviarListas()
                medirPendientes()
            }
        }

        /** REPRODUCIR CARPETA: abre el selector de carpetas del sistema */
        @JavascriptInterface
        fun reproducirCarpeta() {
            main.post { elegirCarpeta.launch(null) }
        }

        /** Guarda las listas de reproducción (JSON) en el celular */
        @JavascriptInterface
        fun guardarListas(json: String) {
            main.post { Biblioteca.guardarListas(this@MainActivity, json) }
        }

        /** La página muestra el ecualizador: solo entonces se mide el espectro */
        @JavascriptInterface
        fun setEspectroActivo(activo: Boolean) {
            Espectro.activo = activo
        }

        /** Vuelve a leer el almacenamiento (pide el permiso si hace falta) */
        @JavascriptInterface
        fun buscarMusica() {
            main.post {
                if (tienePermisoAudio()) iniciarEscaneo() else pedirAudio.launch(permisoAudio)
            }
        }

        @JavascriptInterface
        fun reproducir(pos: Int) {
            main.post { Reproductor.reproducir(pos) }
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

        /** idsCsv: ids de la biblioteca separados por comas */
        @JavascriptInterface
        fun agregarACola(idsCsv: String, reemplazar: Boolean) {
            main.post {
                Reproductor.agregarAColaPorIds(idsCsv.split(',').filter { it.isNotBlank() }, reemplazar)
            }
        }

        @JavascriptInterface
        fun quitarDeCola(pos: Int) {
            main.post { Reproductor.quitarDeCola(pos) }
        }

        @JavascriptInterface
        fun moverEnCola(desde: Int, hasta: Int) {
            main.post { Reproductor.moverEnCola(desde, hasta) }
        }

        @JavascriptInterface
        fun limpiarCola() {
            main.post { Reproductor.limpiarCola() }
        }

        /** Quita un álbum de la app, sin borrar los archivos del celular */
        @JavascriptInterface
        fun quitarDeBiblioteca(idsCsv: String) {
            main.post {
                Reproductor.quitarDeBiblioteca(idsCsv.split(',').filter { it.isNotBlank() })
                enviarBiblioteca()
                enviarCola()
            }
        }
    }
}
