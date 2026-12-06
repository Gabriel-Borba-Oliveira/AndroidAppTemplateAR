package com.ifpr.androidapptemplatear.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.Locale

/**
 * Cuida da localização do jogador:
 *  - pede a permissão de localização;
 *  - recebe as posições do LocationManager (GPS e rede);
 *  - mostra o endereço atual na tela (Geocoder, fora da thread da interface);
 *  - compara as coordenadas com os pontos turísticos cadastrados e,
 *    ao entrar no raio de um ponto, sorteia um modelo 3D (.glb) e avisa
 *    a tela da câmera pelo callback "aoEncontrarModelo".
 *
 * A tela da câmera continua responsável por carregar e mostrar o modelo.
 * O controlador começa quando a tela fica visível e para ao sair dela.
 */
class LocalizacaoController(
    private val fragment: Fragment
) : LocationListener, DefaultLifecycleObserver {

    /** Um ponto turístico: o raio é medido a partir desta coordenada. */
    data class Lugar(
        val nome: String,
        val latitude: Double,
        val longitude: Double
    )

    companion object {
        /** Entrada: o encontro acontece a até 100 m do ponto. */
        const val RAIO_ENTRADA_M = 100f

        /** Saída: só libera uma nova visita depois de passar de 125 m. */
        const val RAIO_SAIDA_M = 125f

        private const val INTERVALO_MS = 5_000L
        private const val DESLOCAMENTO_MINIMO_M = 5f

        /** Posições antigas ou imprecisas não geram encontros. */
        private const val IDADE_MAXIMA_MS = 60_000L
        private const val PRECISAO_MAXIMA_M = 50f
    }

    /**
     * Pontos turísticos de Ponta Grossa e região (mínimo de cinco).
     * Coordenadas: latitude, longitude. Para trocar ou acrescentar,
     * clique com o botão direito no ponto no Google Maps e copie.
     */
    private val lugares = listOf(
        Lugar(
            nome = "Catedral Sant'Ana",
            latitude = -25.097922,
            longitude = -50.159264
        ),
        Lugar(
            nome = "Buraco do Padre",
            latitude = -25.171792,
            longitude = -49.968547
        ),
        Lugar(
            nome = "Arenitos - Parque Estadual de Vila Velha",
            latitude = -25.252578,
            longitude = -50.001514
        ),
        Lugar(
            nome = "Furnas - Parque Estadual de Vila Velha",
            latitude = -25.222817,
            longitude = -50.040250
        ),
        Lugar(
            nome = "Lagoa Dourada - Parque Estadual de Vila Velha",
            latitude = -25.243636,
            longitude = -50.031061
        )

        // PARA TESTAR PERTO DE VOCÊ: tire as barras da linha abaixo e
        // troque pelas coordenadas do lugar onde você está.
        , Lugar("Ponto de teste", latitude = -25.057714, longitude = -50.218969)
    )

    /** Ponto em que o jogador está agora (null = fora de qualquer área). */
    var lugarAtual: Lugar? = null
        private set

    /** Avisado quando o jogador encontra um modelo (nome do arquivo .glb). */
    var aoEncontrarModelo: ((String) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())

    private var locationManager: LocationManager? = null
    private var textoEndereco: TextView? = null
    private var painel: TextView? = null
    private var consultandoEndereco = false
    private var pediuPermissao = false

    private val permissionLauncher =
        fragment.registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) {
            if (temPermissao()) {
                iniciarAtualizacoes()
            } else {
                mostrarTexto("Permissão de localização negada.")
            }
        }

    // ---- Ligação com a tela ---------------------------------------------

    /**
     * Cria o painel de endereço (por código) dentro do [parent] e passa a
     * acompanhar o ciclo de vida da tela.
     */
    fun conectar(parent: ViewGroup, aoEncontrar: (String) -> Unit) {
        aoEncontrarModelo = aoEncontrar

        criarPainel(parent)

        fragment.viewLifecycleOwner.lifecycle.addObserver(this)
    }

    /**
     * Pede a permissão de localização (uma vez) e começa a receber posições.
     * Chamado quando a partida começa.
     */
    fun iniciar() {
        when {
            temPermissao() -> iniciarAtualizacoes()

            !pediuPermissao -> {
                pediuPermissao = true
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }

            else -> mostrarTexto("Permissão de localização negada.")
        }
    }

    /** Nova partida: libera uma nova visita ao ponto onde o jogador está. */
    fun reiniciarVisita() {
        lugarAtual = null
    }

    fun parar() {
        locationManager?.removeUpdates(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        if (temPermissao()) iniciarAtualizacoes()
    }

    override fun onStop(owner: LifecycleOwner) {
        parar()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        parar()

        painel?.let { (it.parent as? ViewGroup)?.removeView(it) }
        painel = null
        textoEndereco = null

        aoEncontrarModelo = null
        owner.lifecycle.removeObserver(this)
    }

    // ---- Localização -----------------------------------------------------

    private fun temPermissao(): Boolean {
        val context = fragment.context ?: return false

        val precisa = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val aproximada = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        return precisa || aproximada
    }

    @SuppressLint("MissingPermission")
    private fun iniciarAtualizacoes() {
        val context = fragment.context ?: return

        val manager =
            context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                ?: return

        locationManager = manager
        manager.removeUpdates(this)

        var recebendo = false

        for (provedor in listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER
        )) {
            try {
                if (!manager.isProviderEnabled(provedor)) continue

                manager.requestLocationUpdates(
                    provedor,
                    INTERVALO_MS,
                    DESLOCAMENTO_MINIMO_M,
                    this,
                    Looper.getMainLooper()
                )

                recebendo = true

                // Usa a última posição conhecida para mostrar o endereço logo.
                manager.getLastKnownLocation(provedor)?.let { onLocationChanged(it) }

            } catch (_: SecurityException) {
                // Sem a permissão exigida por este provedor.
            } catch (_: IllegalArgumentException) {
                // Provedor indisponível neste aparelho.
            }
        }

        if (!recebendo) {
            mostrarTexto("Ative a localização do aparelho.")
        } else if (textoEndereco?.text.isNullOrBlank()) {
            mostrarTexto("Buscando localização…")
        }
    }

    override fun onLocationChanged(location: Location) {
        atualizarEndereco(location)
        verificarEncontro(location)
    }

    // O Android antigo (API 24 a 29) exige estes três métodos.
    @Deprecated("Exigido por versões antigas do Android")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
    }

    override fun onProviderEnabled(provider: String) {
        if (temPermissao()) iniciarAtualizacoes()
    }

    override fun onProviderDisabled(provider: String) {
    }

    // ---- Endereço ----------------------------------------------------------

    /** O Geocoder faz rede: roda em outra thread para não travar a tela. */
    @Suppress("DEPRECATION")
    private fun atualizarEndereco(location: Location) {
        val context = fragment.context?.applicationContext ?: return

        if (consultandoEndereco) return
        consultandoEndereco = true

        Thread {
            val endereco: String? = try {
                if (Geocoder.isPresent()) {
                    Geocoder(context, Locale("pt", "BR"))
                        .getFromLocation(
                            location.latitude,
                            location.longitude,
                            1
                        )
                        ?.firstOrNull()
                        ?.getAddressLine(0)
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }

            handler.post {
                consultandoEndereco = false

                mostrarTexto(
                    if (endereco.isNullOrBlank()) {
                        "Endereço indisponível"
                    } else {
                        endereco
                    }
                )
            }
        }.start()
    }

    // ---- Encontros ---------------------------------------------------------

    private fun distanciaEmMetros(location: Location, lugar: Lugar): Float {
        val resultado = FloatArray(1)

        Location.distanceBetween(
            location.latitude,
            location.longitude,
            lugar.latitude,
            lugar.longitude,
            resultado
        )

        return resultado[0]
    }

    private fun verificarEncontro(location: Location) {
        // Posição antiga ou imprecisa não gera encontro.
        val idadeMs =
            (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) /
                    1_000_000L

        if (idadeMs > IDADE_MAXIMA_MS) return
        if (!location.hasAccuracy() || location.accuracy > PRECISAO_MAXIMA_M) return

        // Já está em um ponto: só libera nova visita depois de passar de 125 m.
        val atual = lugarAtual

        if (atual != null) {
            if (distanciaEmMetros(location, atual) > RAIO_SAIDA_M) {
                lugarAtual = null
            } else {
                return
            }
        }

        // Entrou na área (até 100 m) de algum ponto? Fica com o mais próximo.
        val lugar = lugares
            .map { it to distanciaEmMetros(location, it) }
            .filter { it.second <= RAIO_ENTRADA_M }
            .minByOrNull { it.second }
            ?.first
            ?: return

        val modelos = listarModelos()
        if (modelos.isEmpty()) return

        lugarAtual = lugar

        val sorteado = modelos.random()
        aoEncontrarModelo?.invoke(sorteado)
    }

    /** Arquivos .glb na raiz da pasta assets. */
    private fun listarModelos(): List<String> {
        val assets = fragment.context?.assets ?: return emptyList()

        return try {
            assets.list("")
                ?.filter { it.endsWith(".glb", ignoreCase = true) }
                ?.sorted()
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    // ---- Interface (painel de endereço, criado por código) -----------------

    private fun criarPainel(parent: ViewGroup) {
        val context = fragment.requireContext()

        // Recria o painel se a tela foi recriada.
        painel?.let { (it.parent as? ViewGroup)?.removeView(it) }

        val texto = TextView(context).apply {
            text = "Buscando localização…"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(190, 25, 30, 35))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            maxLines = 2
        }

        val parametros = if (parent is ConstraintLayout) {
            ConstraintLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                topMargin = dp(60)
                marginStart = dp(12)
                marginEnd = dp(12)
            }
        } else {
            ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(60)
                marginStart = dp(12)
                marginEnd = dp(12)
            }
        }

        parent.addView(texto, parametros)
        texto.bringToFront()

        painel = texto
        textoEndereco = texto
    }

    private fun mostrarTexto(texto: String) {
        textoEndereco?.text = texto
    }

    private fun dp(valor: Int): Int {
        return (valor * fragment.resources.displayMetrics.density).toInt()
    }
}
