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

class LocalizacaoController(
    private val fragment: Fragment
) : LocationListener, DefaultLifecycleObserver {

    data class Lugar(
        val nome: String,
        val latitude: Double,
        val longitude: Double
    )

    companion object {
        const val RAIO_ENTRADA_M = 100f

        const val RAIO_SAIDA_M = 125f

        private const val INTERVALO_MS = 5_000L
        private const val DESLOCAMENTO_MINIMO_M = 5f

        private const val IDADE_MAXIMA_MS = 60_000L
        private const val PRECISAO_MAXIMA_M = 50f
    }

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
        ),
        Lugar(
            nome = "Ponto de teste",
            latitude = -25.057708,
            longitude = -50.219206
        )
    )

    var lugarAtual: Lugar? = null
        private set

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

    fun conectar(parent: ViewGroup, aoEncontrar: (String) -> Unit) {
        aoEncontrarModelo = aoEncontrar

        criarPainel(parent)

        fragment.viewLifecycleOwner.lifecycle.addObserver(this)
    }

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

                manager.getLastKnownLocation(provedor)?.let {
                    onLocationChanged(it)
                }

            } catch (_: SecurityException) {
            } catch (_: IllegalArgumentException) {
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

    @Deprecated("Exigido por versões antigas do Android")
    override fun onStatusChanged(
        provider: String?,
        status: Int,
        extras: Bundle?
    ) {
    }

    override fun onProviderEnabled(provider: String) {
        if (temPermissao()) iniciarAtualizacoes()
    }

    override fun onProviderDisabled(provider: String) {
    }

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
                        ?.let { resultado ->
                            val cidade = resultado.locality
                                ?: resultado.subAdminArea

                            val estado = resultado.adminArea

                            listOfNotNull(cidade, estado)
                                .distinct()
                                .joinToString(" - ")
                                .takeIf { it.isNotBlank() }
                        }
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
                        "Localização indisponível"
                    } else {
                        endereco
                    }
                )
            }
        }.start()
    }

    private fun distanciaEmMetros(
        location: Location,
        lugar: Lugar
    ): Float {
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
        val idadeMs =
            (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) /
                    1_000_000L

        if (idadeMs > IDADE_MAXIMA_MS) return
        if (!location.hasAccuracy() || location.accuracy > PRECISAO_MAXIMA_M) return

        val atual = lugarAtual

        if (atual != null) {
            if (distanciaEmMetros(location, atual) > RAIO_SAIDA_M) {
                lugarAtual = null
            } else {
                return
            }
        }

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

    private fun criarPainel(parent: ViewGroup) {
        val context = fragment.requireContext()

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
