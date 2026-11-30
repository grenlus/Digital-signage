package com.grenlus.player

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.grenlus.player.databinding.ActivityPlayerBinding
import com.grenlus.player.datos.ContenidoLocal
import com.grenlus.player.datos.Identidad
import com.grenlus.player.datos.Imagenes
import com.grenlus.player.datos.Sincronizador
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * La pantalla que ve el publico. No tiene botones ni menu: se abre y no se
 * cierra nunca.
 *
 * Reproduce siempre desde el disco del dispositivo, nunca por streaming. Por
 * eso sigue funcionando con Internet cortado, que es el requisito central del
 * producto.
 */
class PlayerActivity : AppCompatActivity() {

    private lateinit var vista: ActivityPlayerBinding
    private lateinit var identidad: Identidad
    private lateinit var sincronizador: Sincronizador

    private var exo: ExoPlayer? = null
    private var lista: List<ContenidoLocal> = emptyList()
    private var indice = 0

    /**
     * Cambia cada vez que se pasa a otro contenido, se apaga o se detiene.
     * Una imagen que termina de cargar o un temporizador que vence con otro
     * turno quedaron viejos y no deben tocar la pantalla.
     */
    private var turno = 0

    /** Contenidos seguidos que no se pudieron mostrar. Vuelve a 0 con uno que anda. */
    private var fallidosSeguidos = 0

    /** La oficina la apago: se muestra negro aunque haya contenido listo. */
    private var apagada = false

    /*
     * Estado de las transiciones.
     *
     * Antes cada contenido se cargaba recien cuando le tocaba: el video se
     * preparaba de cero (negro hasta el primer cuadro) y la imagen aparecia de
     * golpe al terminar de decodificarse. Ahora, mientras se muestra uno, el
     * siguiente ya queda listo, y el cambio es un fundido.
     */

    /** Las dos capas de imagen; se alternan para fundir una sobre otra. */
    private lateinit var capas: Array<ImageView>
    private var capaFrente = 0

    /** Archivo que muestra la capa de adelante, o null si no hay imagen arriba. */
    private var imagenEnFrente: File? = null

    /** La imagen siguiente, ya decodificada mientras se mostraba la actual. */
    private var precargada: Pair<File, Bitmap>? = null

    /** Video cargado en pausa, con su primer cuadro listo, esperando su turno. */
    private var videoPreparado: File? = null

    /** El video que esta en pantalla; null mientras se muestra una imagen. */
    private var videoActual: File? = null

    /** El reproductor ya dibujo un cuadro del video cargado. */
    private var primerCuadroListo = false

    /** Hay que destapar el video apenas dibuje su primer cuadro. */
    private var destaparAlPrimerCuadro = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        identidad = Identidad(this)
        if (!identidad.configurada) {
            // Sin codigo ni token no hay nada que reproducir: se pide la
            // configuracion inicial.
            startActivity(Intent(this, ConfiguracionActivity::class.java))
            finish()
            return
        }

        vista = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(vista.root)
        capas = arrayOf(vista.imagenA, vista.imagenB)

        // Una cartelera que se apaga sola no sirve de nada.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        pantallaCompleta()

        sincronizador = Sincronizador(this, identidad)

        // Arranca con lo que ya estaba bajado: si no hay Internet al prender,
        // igual muestra algo en vez de quedarse en negro esperando.
        lista = sincronizador.contenidosEnDisco()
        // Si quedo apagada, arranca en negro: un corte de luz a la noche no
        // deberia encender la carteleria hasta que la oficina lo decida.
        apagada = !identidad.encendida
        when {
            apagada -> {
                vista.cortina.visibility = View.VISIBLE
                mostrarEstado(null)
            }
            lista.isNotEmpty() -> {
                mostrarEstado(null)
                reproducirDesde(0)
            }
            else -> mostrarEstado("Esperando contenido…")
        }

        lanzarHeartbeat()
        lanzarSincronizacion()
    }

    /** Cada 20 segundos, como indica el flujo 6.5 de la guia. */
    private fun lanzarHeartbeat() = lifecycleScope.launch {
        while (isActive) {
            try {
                withContext(Dispatchers.IO) { sincronizador.enviarHeartbeat() }
            } catch (e: Exception) {
                // Sin Internet el heartbeat falla y esta bien: el panel va a
                // mostrar la pantalla como OFFLINE, que es la verdad.
                Log.w(TAG, "Heartbeat fallido: ${e.message}")
            }
            delay(20_000)
        }
    }

    private fun lanzarSincronizacion() = lifecycleScope.launch {
        while (isActive) {
            try {
                val config = withContext(Dispatchers.IO) { sincronizador.consultar() }

                // Antes de descargar: prender o apagar tiene que verse en el
                // acto. Al prender se muestra lo que ya esta en disco, y si
                // hay playlist nueva se pasa a ella cuando termine de bajar.
                aplicarEncendido(config.encendida)

                val nueva = withContext(Dispatchers.IO) { sincronizador.sincronizar(config) }

                // null significa "no cambio nada": se sigue reproduciendo sin
                // interrumpir. Cortar la reproduccion en cada consulta seria
                // un parpadeo cada 30 segundos.
                when {
                    nueva == null -> Unit

                    // El servidor dijo que esta pantalla no tiene nada que
                    // mostrar: se apaga. Es como la oficina detiene una TV.
                    nueva.isEmpty() -> {
                        Log.i(TAG, "Sin contenido asignado: se detiene")
                        detener()
                    }

                    else -> {
                        Log.i(TAG, "Playlist nueva con ${nueva.size} contenidos")
                        lista = nueva
                        fallidosSeguidos = 0
                        // Lo precargado era de la playlist anterior.
                        precargada = null
                        videoPreparado = null
                        mostrarEstado(null)
                        reproducirDesde(0)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Sincronizacion fallida: ${e.message}")
                if (lista.isEmpty()) mostrarEstado("Sin conexion con el servidor")
            }
            delay(30_000)
        }
    }

    private fun reproducirDesde(posicion: Int) {
        // Apagada no se muestra nada, aunque lo pida el temporizador de una
        // imagen que estaba en pantalla al momento de apagar.
        if (lista.isEmpty() || apagada) return
        indice = posicion % lista.size
        turno++
        vista.cortina.visibility = View.GONE
        val actual = lista[indice]

        if (actual.esVideo) mostrarVideo(actual) else mostrarImagen(actual)
    }

    private fun reproductor(): ExoPlayer = exo ?: ExoPlayer.Builder(this).build().also {
        exo = it
        vista.video.player = it
        it.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(estado: Int) {
                when (estado) {
                    Player.STATE_READY -> if (videoActual != null) fallidosSeguidos = 0
                    // Al terminar el video se pasa al siguiente: asi la lista
                    // gira sola sin que nadie la toque. Solo si es el que esta
                    // en pantalla: uno precargado en pausa no termina nunca,
                    // pero uno que quedo sonando debajo de una imagen si.
                    Player.STATE_ENDED -> if (videoActual != null) siguiente()
                    Player.STATE_BUFFERING, Player.STATE_IDLE -> Unit
                }
            }

            override fun onRenderedFirstFrame() {
                primerCuadroListo = true
                if (destaparAlPrimerCuadro) destaparVideo()
            }

            /**
             * Entro solo el video que estaba encolado detras del actual. Es el
             * paso de video a video sin corte: no hubo que cargar nada.
             */
            override fun onMediaItemTransition(item: MediaItem?, razon: Int) {
                if (razon != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) return
                if (videoActual == null || lista.isEmpty()) return
                indice = (indice + 1) % lista.size
                turno++
                videoActual = lista[indice].archivo
                // El que termino ya no hace falta en la cola.
                if (it.currentMediaItemIndex > 0) {
                    it.removeMediaItems(0, it.currentMediaItemIndex)
                }
                prepararDetrasDelVideo()
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "No se pudo reproducir: ${error.errorCodeName}")
                if (videoActual == null) {
                    // Fallo el video precargado mientras se veia una imagen. No
                    // se saltea todavia: cuando le toque se reintenta, y si
                    // vuelve a fallar ahi si se pasa al siguiente.
                    videoPreparado = null
                    return
                }
                // Sin esto un video que no se puede reproducir no terminaba
                // nunca y la TV quedaba trabada en el. Pasa en TV Box baratos
                // con videos 4K o H.265 que el celular si reproduce.
                contenidoFallido()
            }
        })
    }

    private fun mostrarVideo(contenido: ContenidoLocal) {
        val reproductor = reproductor()

        if (videoPreparado == contenido.archivo && reproductor.mediaItemCount > 0) {
            // Ya estaba cargado, con el primer cuadro dibujado debajo de la
            // imagen: arranca en el acto.
            reproductor.play()
        } else {
            primerCuadroListo = false
            reproductor.setMediaItem(itemDe(contenido))
            reproductor.prepare()
            reproductor.play()
        }
        videoPreparado = null
        videoActual = contenido.archivo
        // Una playlist de un solo video gira sobre si misma sin recargarlo.
        reproductor.repeatMode =
            if (lista.size == 1) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

        // Si hay una imagen arriba, se funde recien cuando el video ya tiene
        // imagen: destaparlo antes dejaria ver negro.
        if (primerCuadroListo) destaparVideo() else destaparAlPrimerCuadro = true

        prepararDetrasDelVideo()
    }

    /**
     * Deja listo lo que viene despues del video que suena: si es otro video,
     * se encola en el mismo reproductor y ExoPlayer pasa sin corte; si es una
     * imagen, se decodifica ahora para que entre sin esperar.
     */
    private fun prepararDetrasDelVideo() {
        if (lista.size < 2) return
        val proximo = lista[(indice + 1) % lista.size]
        val reproductor = exo ?: return
        if (proximo.esVideo) {
            if (reproductor.mediaItemCount < 2) reproductor.addMediaItem(itemDe(proximo))
        } else {
            precargarImagen(proximo)
        }
    }

    /** Funde hacia afuera las imagenes que tapan al video. */
    private fun destaparVideo() {
        destaparAlPrimerCuadro = false
        imagenEnFrente = null
        val miTurno = turno
        capas.forEach { capa ->
            if (capa.visibility != View.VISIBLE) return@forEach
            capa.animate().cancel()
            capa.animate().alpha(0f).setDuration(FUNDIDO_MS).withEndAction {
                // Si mientras tanto entro otra imagen en esta capa, no se toca.
                if (miTurno == turno) {
                    capa.visibility = View.GONE
                    capa.setImageDrawable(null)
                }
            }
        }
    }

    private fun mostrarImagen(contenido: ContenidoLocal) {
        val miTurno = turno
        val duracion = (contenido.duracionSegundos ?: 10) * 1000L

        lifecycleScope.launch {
            // Una playlist de una sola imagen no se funde sobre si misma.
            if (lista.size == 1 && imagenEnFrente == contenido.archivo) {
                delay(duracion)
                if (miTurno == turno) siguiente()
                return@launch
            }

            // Decodificar una foto grande tarda: fuera del hilo de la
            // pantalla, y en lo posible ya se hizo mientras se veia la anterior.
            val imagen = tomarPrecargada(contenido.archivo)
                ?: withContext(Dispatchers.IO) { decodificar(contenido.archivo) }

            // Mientras cargaba pudo entrar otra playlist o apagarse la TV.
            if (miTurno != turno || apagada) return@launch

            if (imagen == null) {
                Log.w(TAG, "No se pudo mostrar la imagen ${contenido.archivo.name}")
                contenidoFallido()
                return@launch
            }

            // Desde aca el video, si habia uno, deja de ser el que esta en
            // pantalla: si termina debajo de la imagen no debe avanzar nada.
            videoActual = null
            destaparAlPrimerCuadro = false
            fundirImagen(imagen, miTurno)
            imagenEnFrente = contenido.archivo
            fallidosSeguidos = 0

            // Una imagen no termina sola: hay que contarle el tiempo. Si no
            // vino duracion se usan 10 segundos, para no dejarla fija.
            delay(duracion)
            if (miTurno == turno) siguiente()
        }
    }

    /**
     * Pone la imagen en la capa de atras y la sube por encima de la actual con
     * un fundido. Recien al terminar se carga lo que sigue: hacerlo antes
     * podria dejar ver un cuadro negro del video a traves del fundido.
     */
    private fun fundirImagen(imagen: Bitmap, miTurno: Int) {
        val nueva = capas[1 - capaFrente]
        val vieja = capas[capaFrente]
        capaFrente = 1 - capaFrente

        nueva.animate().cancel()
        nueva.setImageBitmap(imagen)
        nueva.alpha = 0f
        nueva.visibility = View.VISIBLE
        nueva.bringToFront()
        vista.cortina.bringToFront()
        vista.estado.bringToFront()

        nueva.animate().alpha(1f).setDuration(FUNDIDO_MS).withEndAction {
            if (miTurno != turno) return@withEndAction
            vieja.animate().cancel()
            vieja.visibility = View.GONE
            vieja.setImageDrawable(null)
            // El video de abajo ya no se ve: que no siga sonando.
            exo?.pause()
            prepararDetrasDeLaImagen()
        }
    }

    /**
     * Mientras dura la imagen se deja listo lo que sigue. Un video se carga en
     * pausa, asi dibuja su primer cuadro debajo de la imagen y al tocarle
     * arranca sin pasar por negro.
     */
    private fun prepararDetrasDeLaImagen() {
        if (lista.size < 2) return
        val proximo = lista[(indice + 1) % lista.size]
        if (proximo.esVideo) {
            val reproductor = reproductor()
            primerCuadroListo = false
            reproductor.repeatMode = Player.REPEAT_MODE_OFF
            reproductor.setMediaItem(itemDe(proximo))
            reproductor.playWhenReady = false
            reproductor.prepare()
            videoPreparado = proximo.archivo
        } else {
            precargarImagen(proximo)
        }
    }

    private fun precargarImagen(contenido: ContenidoLocal) {
        if (precargada?.first == contenido.archivo) return
        val miTurno = turno
        lifecycleScope.launch {
            val imagen = withContext(Dispatchers.IO) { decodificar(contenido.archivo) }
            if (imagen != null && miTurno == turno) precargada = contenido.archivo to imagen
        }
    }

    /** La imagen precargada, si es la que se pide. Se consume al tomarla. */
    private fun tomarPrecargada(archivo: File): Bitmap? {
        val guardada = precargada ?: return null
        precargada = null
        return if (guardada.first == archivo) guardada.second else null
    }

    private fun decodificar(archivo: File): Bitmap? {
        val pantalla = resources.displayMetrics
        val ancho = maxOf(pantalla.widthPixels, pantalla.heightPixels)
        val alto = minOf(pantalla.widthPixels, pantalla.heightPixels)
        return Imagenes.cargarReducida(archivo, ancho, alto)
    }

    private fun itemDe(contenido: ContenidoLocal) =
        MediaItem.fromUri(contenido.archivo.toURI().toString())

    /**
     * Deja la pantalla en negro sin cerrar la app: corta el video, descarta
     * lo precargado y tapa todo con la cortina.
     */
    private fun ocultarTodo() {
        exo?.stop()
        exo?.clearMediaItems()
        videoActual = null
        videoPreparado = null
        primerCuadroListo = false
        destaparAlPrimerCuadro = false
        precargada = null
        imagenEnFrente = null
        capas.forEach {
            it.animate().cancel()
            it.visibility = View.GONE
            it.setImageDrawable(null)
        }
        vista.cortina.visibility = View.VISIBLE
        vista.cortina.bringToFront()
        vista.estado.bringToFront()
    }

    private fun siguiente() = reproducirDesde(indice + 1)

    /**
     * Saltea el contenido que no se pudo mostrar. Si fallan todos seguidos,
     * espera antes de reintentar: si no, una playlist de un solo video roto
     * giraria en falso a toda velocidad.
     */
    private fun contenidoFallido() {
        if (lista.isEmpty() || apagada) return
        fallidosSeguidos++
        if (fallidosSeguidos < lista.size) {
            siguiente()
            return
        }

        Log.w(TAG, "No se pudo mostrar ningun contenido: se reintenta en 30 s")
        fallidosSeguidos = 0
        turno++
        ocultarTodo()
        mostrarEstado(getString(R.string.no_se_pudo_reproducir))

        val miTurno = turno
        lifecycleScope.launch {
            delay(30_000)
            if (miTurno == turno) {
                mostrarEstado(null)
                siguiente()
            }
        }
    }

    /*
     * Abrir la configuracion manteniendo apretado.
     *
     * Cinco segundos y no el toque largo de Android (medio segundo): la TV esta
     * en un local, y alguien apoyando la mano en un totem no deberia abrirla
     * por accidente. Funciona con el dedo en un celular y con el boton OK del
     * control remoto en un TV Box, que no tiene pantalla tactil.
     */

    private val abrirConfiguracion = Runnable {
        android.widget.Toast.makeText(
            this, R.string.abriendo_configuracion, android.widget.Toast.LENGTH_SHORT
        ).show()
        startActivity(Intent(this, ConfiguracionActivity::class.java))
        finish()
    }

    override fun dispatchTouchEvent(evento: android.view.MotionEvent): Boolean {
        // Si la app arranco sin configurar, onCreate redirige antes de crear la
        // vista: sin esta guarda un toque en ese instante la haria crashear.
        if (!::vista.isInitialized) return super.dispatchTouchEvent(evento)
        when (evento.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN ->
                vista.root.postDelayed(abrirConfiguracion, MANTENER_PARA_CONFIGURAR_MS)
            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_CANCEL ->
                vista.root.removeCallbacks(abrirConfiguracion)
        }
        return super.dispatchTouchEvent(evento)
    }

    override fun onKeyDown(codigo: Int, evento: android.view.KeyEvent): Boolean {
        // repeatCount == 0 es la primera pulsacion: mientras se mantiene,
        // Android repite el evento y no hay que reprogramar el temporizador.
        if (esBotonOk(codigo) && evento.repeatCount == 0 && ::vista.isInitialized) {
            vista.root.postDelayed(abrirConfiguracion, MANTENER_PARA_CONFIGURAR_MS)
            return true
        }
        return super.onKeyDown(codigo, evento)
    }

    override fun onKeyUp(codigo: Int, evento: android.view.KeyEvent): Boolean {
        if (esBotonOk(codigo) && ::vista.isInitialized) {
            vista.root.removeCallbacks(abrirConfiguracion)
            return true
        }
        return super.onKeyUp(codigo, evento)
    }

    private fun esBotonOk(codigo: Int) =
        codigo == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
            codigo == android.view.KeyEvent.KEYCODE_ENTER

    /** Deja la pantalla en negro con un aviso, sin cerrar la app. */
    private fun detener() {
        lista = emptyList()
        indice = 0
        turno++
        ocultarTodo()
        if (!apagada) mostrarEstado("Sin contenido asignado")
    }

    /**
     * Pasa entre encendida y apagada solo cuando el estado cambia, para no
     * reiniciar la reproduccion en cada consulta.
     *
     * Apagar no borra nada: la lista y los archivos quedan, y al prender se
     * retoma desde donde estaba sin descargar de nuevo.
     */
    private fun aplicarEncendido(encendida: Boolean) {
        if (!encendida && !apagada) {
            Log.i(TAG, "Apagada desde el panel")
            apagada = true
            turno++
            ocultarTodo()
            mostrarEstado(null)
        } else if (encendida && apagada) {
            Log.i(TAG, "Encendida desde el panel")
            apagada = false
            if (lista.isEmpty()) {
                mostrarEstado("Esperando contenido…")
            } else {
                mostrarEstado(null)
                reproducirDesde(indice)
            }
        }
    }

    private fun mostrarEstado(texto: String?) {
        vista.estado.visibility = if (texto == null) View.GONE else View.VISIBLE
        vista.estado.text = texto
    }

    private fun pantallaCompleta() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    override fun onDestroy() {
        if (::vista.isInitialized) vista.root.removeCallbacks(abrirConfiguracion)
        exo?.release()
        exo = null
        super.onDestroy()
    }

    private companion object {
        const val TAG = "PlayerActivity"
        const val MANTENER_PARA_CONFIGURAR_MS = 5_000L

        /** Lo que tarda el fundido entre un contenido y el siguiente. */
        const val FUNDIDO_MS = 800L
    }
}
