package com.ifpr.androidapptemplatear.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.HitResult
import com.google.ar.core.Plane
import com.google.ar.core.Pose
import com.google.ar.core.TrackingState
import com.ifpr.androidapptemplatear.R
import io.github.sceneview.SceneView
import io.github.sceneview.ar.ARSceneView
import io.github.sceneview.ar.node.AnchorNode
import io.github.sceneview.math.Position
import io.github.sceneview.node.ModelNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.random.Random

class CameraFragment : Fragment() {

    private enum class Mode {
        CHECKING,
        AR,
        CAMERA,
        STATIC
    }

    companion object {
        private const val AVAILABILITY_TIMEOUT_MS = 4000L
        private const val AR_TIMEOUT_MS = 15000L
        private const val CAMERA_TIMEOUT_MS = 8000L

        // Regras do jogo
        private const val SPAWN_MIN_MS = 1200L
        private const val SPAWN_MAX_MS = 2200L
        private const val TEMPO_ALVO_MS = 2500L
        private const val CHANCE_OBSTACULO = 35 // em %

        // Modelos 3D (.glb da pasta assets) usados como alvos
        private const val ARQUIVO_ITEM = "coin.glb"
        private const val ARQUIVO_OBSTACULO = "crystal.glb"

        // Som de fundo em loop (ambient.wav). Mude para true para ligar.
        private const val SOM_AMBIENTE_ATIVO = false

        // Tamanho dos alvos (em metros / unidades da cena)
        private const val ESCALA_ALVO_TELA = 0.22f // modo câmera/sem AR
        private const val ESCALA_ALVO_AR = 0.10f   // modo AR

        // Onde os alvos podem aparecer (modo câmera/sem AR): metade da
        // largura e faixa de altura. Diminua se ainda saírem da tela.
        private const val ALCANCE_X_TELA = 0.22f
        private const val ALTURA_MIN_TELA = -0.05f
        private const val ALTURA_MAX_TELA = 0.55f

        // Nomes mostrados na tela de regras (troque junto com os arquivos)
        private const val NOME_ITEM = "moedas"
        private const val NOME_OBSTACULO = "cristais"
    }

    private var mode = Mode.CHECKING

    private var container: FrameLayout? = null
    private var placeButton: ExtendedFloatingActionButton? = null
    private var statusText: TextView? = null
    private var overlay: View? = null

    private var sceneView: SceneView? = null
    private var arView: ARSceneView? = null

    private var modelNode: ModelNode? = null
    private var anchorNode: AnchorNode? = null
    private var placementHit: HitResult? = null

    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraPreview: Preview? = null

    private var loadJob: Job? = null
    private var availabilityJob: Job? = null
    private var arWatchdogJob: Job? = null
    private var cameraWatchdogJob: Job? = null

    private var generation = 0
    private var modelGeneration = 0
    private var pendingAr = false

    private var arTracking = false
    private var cameraStreaming = false

    private var currentModelFile = "neutrofilo.glb"

    private lateinit var sharedViewModel: SharedModelViewModel

    // Localização, endereço e encontros com os pontos turísticos
    private val localizacaoController = LocalizacaoController(this)

    // ---- Estado e interface do jogo (vidas, pontos e condição de derrota)
    private lateinit var gameViewModel: GameViewModel
    private var scoreText: TextView? = null
    private var livesText: TextView? = null
    private val alvos = mutableListOf<ModelNode>()
    private var ultimaPoseCamera: Pose? = null
    private var spawnJob: Job? = null
    private var rulesDialog: AlertDialog? = null
    private var ambientPlayer: MediaPlayer? = null

    private val permissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (container != null) {
                when {
                    !granted -> startPreview(useCamera = false)
                    pendingAr -> startAr()
                    else -> startPreview(useCamera = true)
                }
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(
            R.layout.fragment_camera,
            parent,
            false
        )
    }

    override fun onViewCreated(
        view: View,
        savedInstanceState: Bundle?
    ) {
        super.onViewCreated(view, savedInstanceState)

        container = view.findViewById(R.id.sceneContainer)
        placeButton = view.findViewById(R.id.place)
        scoreText = view.findViewById(R.id.score)
        livesText = view.findViewById(R.id.lives)

        createControls()

        gameViewModel =
            ViewModelProvider(requireActivity())[GameViewModel::class.java]

        gameViewModel.pontos.observe(viewLifecycleOwner) { pontos ->
            scoreText?.text = "Moedas: $pontos"
        }

        gameViewModel.vidas.observe(viewLifecycleOwner) { vidas ->
            atualizarVidas(vidas)
        }

        sharedViewModel =
            ViewModelProvider(requireActivity())[
                SharedModelViewModel::class.java
            ]

        val selectedModel = sharedViewModel.selectedModel.value

        if (!selectedModel.isNullOrBlank()) {
            currentModelFile = selectedModel
        } else {
            sharedViewModel.selectModel(currentModelFile)
        }

        sharedViewModel.selectedModel.observe(viewLifecycleOwner) { path ->
            if (!path.isNullOrBlank() && path != currentModelFile) {
                currentModelFile = path
                loadModel()
            }
        }

        // Pontuação por modelo novo encontrado (aparece acima do botão).
        val textoPontos = view.findViewById<TextView>(R.id.textPontuacao)

        sharedViewModel.pontuacao.observe(viewLifecycleOwner) { pontos ->
            textoPontos.text = "Pontos: $pontos"
        }

        // Cada encontro por localização sorteia um modelo e pode pontuar.
        (view as? ViewGroup)?.let { raiz ->
            localizacaoController.conectar(raiz) { arquivo ->
                if (gameViewModel.jogoIniciado && !gameViewModel.jogoEncerrado) {
                    sharedViewModel.selectModel(arquivo)

                    val novo = sharedViewModel.registrarEncontro(arquivo)
                    val lugar = localizacaoController.lugarAtual?.nome ?: "este ponto"

                    Toast.makeText(
                        requireContext(),
                        if (novo) {
                            "Você encontrou um modelo em $lugar! +10 pontos"
                        } else {
                            "Modelo já encontrado nesta partida. Sem pontos."
                        },
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        textoPontos.bringToFront()
        placeButton?.bringToFront()

        placeButton?.setOnClickListener {
            if (gameViewModel.jogoEncerrado) return@setOnClickListener

            when (mode) {
                Mode.AR -> placeModel()

                Mode.CAMERA,
                Mode.STATIC -> {
                    startPreview(useCamera = mode == Mode.CAMERA)
                }

                Mode.CHECKING -> Unit
            }
        }

        checkAvailability()
        prepararPartida()
    }

    private fun createControls() {
        val parent = container?.parent as? ViewGroup ?: return

        val layer = FrameLayout(requireContext())

        val panel = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(Color.argb(190, 25, 30, 35))
        }

        statusText = TextView(requireContext()).apply {
            text = "Preparando visualização…"
            textSize = 13f
            setTextColor(Color.WHITE)
        }

        panel.addView(statusText)

        layer.addView(
            panel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                leftMargin = dp(12)
                rightMargin = dp(12)
                bottomMargin = dp(150)
            }
        )

        parent.addView(
            layer,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        overlay = layer

        parent.findViewById<View>(R.id.titleImage)?.bringToFront()
        scoreText?.bringToFront()
        livesText?.bringToFront()
        placeButton?.bringToFront()
    }

    // =====================================================================
    //  JOGO: vidas, obstáculos, condição de derrota e Game Over
    // =====================================================================

    /**
     * Explica a regra ao jogador antes da partida e só então começa.
     * Se a partida já começou (ex.: o celular foi girado), retoma direto.
     */
    private fun prepararPartida() {
        if (gameViewModel.jogoEncerrado) return

        if (gameViewModel.jogoIniciado) {
            iniciarPartida()
            localizacaoController.iniciar()
            return
        }

        rulesDialog?.dismiss()
        rulesDialog = AlertDialog.Builder(requireContext())
            .setTitle("Como jogar")
            .setMessage(
                "• Você começa com ${GameViewModel.VIDAS_INICIAIS} vidas.\n" +
                        "• Toque nos $NOME_ITEM 3D para ganhar pontos.\n" +
                        "• Não toque nos $NOME_OBSTACULO 3D: " +
                        "cada obstáculo tocado tira 1 vida " +
                        "(há 1 segundo de proteção entre danos).\n" +
                        "• Visite os pontos turísticos: cada modelo novo encontrado " +
                        "vale 10 pontos.\n" +
                        "• Quando as vidas chegarem a zero, é Game Over."
            )
            .setCancelable(false)
            .setPositiveButton("Começar") { _, _ ->
                // Nova partida: zera a pontuação e libera uma nova visita.
                sharedViewModel.reiniciarPontuacao()
                localizacaoController.reiniciarVisita()

                gameViewModel.iniciar()
                iniciarPartida()
                localizacaoController.iniciar()
            }
            .show()
    }

    private fun iniciarPartida() {
        if (gameViewModel.jogoEncerrado) return
        startAmbientSound()
        startSpawner()
    }

    /** Cria alvos em posições aleatórias enquanto a tela está visível. */
    private fun startSpawner() {
        spawnJob?.cancel()

        val owner = viewLifecycleOwner

        spawnJob = owner.lifecycleScope.launch {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                try {
                    while (isActive && !gameViewModel.jogoEncerrado) {
                        delay(Random.nextLong(SPAWN_MIN_MS, SPAWN_MAX_MS))
                        spawnAlvo()
                    }
                } finally {
                    limparAlvos()
                }
            }
        }
    }

    /**
     * Cria um alvo 3D (.glb) na cena.
     * No modo AR, aparece no ambiente, na frente da câmera.
     * Nos outros modos, aparece na frente da câmera virtual.
     */
    private fun spawnAlvo() {
        val scene = sceneView ?: return

        if (gameViewModel.jogoEncerrado) return

        val obstaculo = Random.nextInt(100) < CHANCE_OBSTACULO
        val arquivo = if (obstaculo) ARQUIVO_OBSTACULO else ARQUIVO_ITEM

        val location = modelLocation(arquivo) ?: return
        val posicao = posicaoDoAlvo() ?: return

        val expected = generation
        val isAr = mode == Mode.AR

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val instance =
                    scene.modelLoader.loadModelInstance(location)
                        ?: return@launch

                if (
                    expected != generation ||
                    sceneView !== scene ||
                    gameViewModel.jogoEncerrado
                ) {
                    return@launch
                }

                val node = ModelNode(
                    modelInstance = instance,
                    scaleToUnits = if (isAr) ESCALA_ALVO_AR else ESCALA_ALVO_TELA,
                    centerOrigin = Position(0f, 0f, 0f)
                )

                node.position = posicao

                // Toque no objeto 3D.
                node.onSingleTapConfirmed = {
                    // Remove depois do evento de toque terminar.
                    container?.post { removerAlvo(node) }

                    if (obstaculo) {
                        perderVida()
                    } else {
                        coletarItem()
                    }

                    true
                }

                scene.addChildNode(node)
                alvos.add(node)

                // O alvo some sozinho se o jogador não tocar nele.
                delay(TEMPO_ALVO_MS)
                removerAlvo(node)

            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Se um alvo falhar, o jogo continua com os próximos.
            }
        }
    }

    /** Sorteia onde o alvo aparece (null se ainda não dá para posicionar). */
    private fun posicaoDoAlvo(): Position? {
        val x = Random.nextFloat() * 2f - 1f // de -1 a 1
        val y = Random.nextFloat()           // de 0 a 1

        if (mode == Mode.AR) {
            val pose = ultimaPoseCamera ?: return null
            if (!arTracking) return null

            // Coordenadas da câmera: x = direita, y = cima, -z = à frente.
            val p = pose.transformPoint(
                floatArrayOf(x * 0.15f, y * 0.35f - 0.1f, -1.2f)
            )

            return Position(p[0], p[1], p[2])
        }

        // Câmera virtual em (0, 0, 3) olhando para a origem.
        return Position(
            x * ALCANCE_X_TELA,
            ALTURA_MIN_TELA + y * (ALTURA_MAX_TELA - ALTURA_MIN_TELA),
            0.5f
        )
    }

    private fun removerAlvo(alvo: ModelNode) {
        // Só remove uma vez, mesmo se for chamado duas vezes.
        if (!alvos.remove(alvo)) return

        runCatching {
            sceneView?.removeChildNode(alvo)
            alvo.destroy()
        }
    }

    private fun limparAlvos() {
        alvos.toList().forEach { removerAlvo(it) }
    }

    /** Ação de coleta: bloqueada depois da derrota. */
    private fun coletarItem() {
        if (gameViewModel.jogoEncerrado) return

        gameViewModel.adicionarPonto()
        playCollectSound()
    }

    /** Retira uma vida (com intervalo de 1 s entre danos). */
    private fun perderVida() {
        if (gameViewModel.jogoEncerrado) return

        val agora = SystemClock.elapsedRealtime()

        // false = ainda dentro do intervalo de proteção: não perde vida.
        if (!gameViewModel.registrarDano(agora)) return

        Toast.makeText(
            requireContext(),
            "Obstáculo! Vidas restantes: ${gameViewModel.vidasRestantes}",
            Toast.LENGTH_SHORT
        ).show()

        if (gameViewModel.vidasRestantes == 0) {
            encerrarJogo("Suas vidas acabaram.")
        }
    }

    /** Para tudo e abre a tela de Game Over. */
    private fun encerrarJogo(motivo: String) {
        if (gameViewModel.jogoEncerrado) return
        gameViewModel.encerrar()

        spawnJob?.cancel()
        spawnJob = null
        limparAlvos()
        stopAmbientSound()
        localizacaoController.parar()

        val tela = Intent(requireContext(), GameOverActivity::class.java)
        tela.putExtra("motivo", motivo)
        tela.putExtra("pontos", sharedViewModel.pontuacao.value ?: 0)
        tela.putExtra("moedas", gameViewModel.pontosAtuais)
        startActivity(tela)

        // Fecha a partida para o botão Voltar não retomá-la.
        requireActivity().finish()
    }

    private fun atualizarVidas(vidas: Int) {
        val perdidas = (GameViewModel.VIDAS_INICIAIS - vidas).coerceAtLeast(0)

        livesText?.text = "♥".repeat(vidas) + "♡".repeat(perdidas)
        livesText?.contentDescription = "Vidas: $vidas"
    }

    // ---- Sons ----------------------------------------------------------

    private fun startAmbientSound() {
        if (
            !SOM_AMBIENTE_ATIVO ||
            ambientPlayer != null ||
            !::gameViewModel.isInitialized ||
            !gameViewModel.jogoIniciado ||
            gameViewModel.jogoEncerrado
        ) {
            return
        }

        val context = context ?: return

        val player = MediaPlayer()

        try {
            context.assets.openFd("ambient.wav").use { descriptor ->
                player.setDataSource(
                    descriptor.fileDescriptor,
                    descriptor.startOffset,
                    descriptor.length
                )
            }

            player.isLooping = true
            player.setVolume(0.18f, 0.18f)
            player.prepare()
            player.start()

            ambientPlayer = player
        } catch (_: Exception) {
            // O jogo continua mesmo sem o som ambiente.
            player.release()
        }
    }

    private fun stopAmbientSound() {
        ambientPlayer?.let { player ->
            runCatching {
                player.stop()
                player.release()
            }
        }

        ambientPlayer = null
    }

    private fun playCollectSound() {
        val context = context ?: return

        try {
            context.assets.openFd("collect.wav").use { descriptor ->
                val player = MediaPlayer()

                player.setDataSource(
                    descriptor.fileDescriptor,
                    descriptor.startOffset,
                    descriptor.length
                )
                player.setVolume(0.65f, 0.65f)
                player.setOnCompletionListener { it.release() }
                player.prepare()
                player.start()
            }
        } catch (_: Exception) {
            // O jogo continua mesmo sem o efeito sonoro.
        }
    }

    override fun onResume() {
        super.onResume()
        startAmbientSound()
    }

    override fun onPause() {
        stopAmbientSound()
        super.onPause()
    }

    /**
     * Identificação por características comuns de emuladores.
     * Por escolha deste aplicativo, eles iniciam sem ARCore.
     */
    private fun isEmulator(): Boolean {
        return Build.FINGERPRINT.startsWith("generic") ||
                Build.FINGERPRINT.startsWith("unknown") ||
                Build.MODEL.contains("google_sdk", ignoreCase = true) ||
                Build.MODEL.contains("Emulator", ignoreCase = true) ||
                Build.MODEL.contains(
                    "Android SDK built for",
                    ignoreCase = true
                ) ||
                Build.PRODUCT.contains("sdk", ignoreCase = true) ||
                Build.HARDWARE.contains("goldfish", ignoreCase = true) ||
                Build.HARDWARE.contains("ranchu", ignoreCase = true)
    }

    private fun checkAvailability() {
        availabilityJob?.cancel()

        // Não tenta iniciar ARCore no emulador.
        if (isEmulator()) {
            requestMode(useAr = false)
            return
        }

        val expected = generation
        var resolved = false

        availabilityJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(AVAILABILITY_TIMEOUT_MS)

            if (
                !resolved &&
                container != null &&
                expected == generation
            ) {
                resolved = true
                requestMode(useAr = false)
            }
        }

        try {
            ArCoreApk.getInstance()
                .checkAvailabilityAsync(requireContext()) { availability ->
                    activity?.runOnUiThread {
                        if (
                            !resolved &&
                            container != null &&
                            expected == generation
                        ) {
                            resolved = true
                            availabilityJob?.cancel()
                            availabilityJob = null

                            val installed =
                                availability ==
                                        ArCoreApk.Availability.SUPPORTED_INSTALLED

                            requestMode(useAr = installed)
                        }
                    }
                }
        } catch (_: Exception) {
            if (
                !resolved &&
                container != null &&
                expected == generation
            ) {
                resolved = true
                availabilityJob?.cancel()
                availabilityJob = null

                requestMode(useAr = false)
            }
        }
    }

    private fun requestMode(useAr: Boolean) {
        pendingAr = useAr

        val permitted = ContextCompat.checkSelfPermission(
            requireContext(),
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        when {
            !permitted -> {
                permissionLauncher.launch(Manifest.permission.CAMERA)
            }

            useAr -> startAr()

            else -> startPreview(useCamera = true)
        }
    }

    private fun startAr() {
        val host = container ?: return

        clearScene()
        mode = Mode.AR

        val expected = generation

        statusText?.text = "Aponte para uma mesa ou para o chão."

        placeButton?.apply {
            text = "Posicionar"
            isEnabled = false
        }

        try {
            val ar = ARSceneView(requireContext())

            arView = ar
            sceneView = ar

            ar.configureSession { _, config ->
                config.planeFindingMode =
                    Config.PlaneFindingMode.HORIZONTAL

                config.lightEstimationMode =
                    Config.LightEstimationMode.DISABLED
            }

            ar.onSessionFailed = {
                host.post {
                    if (
                        container != null &&
                        expected == generation &&
                        mode == Mode.AR
                    ) {
                        startPreview(useCamera = true)
                    }
                }
            }

            ar.onSessionUpdated = { _, frame ->
                if (
                    expected == generation &&
                    mode == Mode.AR
                ) {
                    arTracking =
                        frame.camera.trackingState ==
                                TrackingState.TRACKING

                    ultimaPoseCamera = frame.camera.displayOrientedPose

                    if (anchorNode == null) {
                        placementHit =
                            if (
                                arTracking &&
                                ar.width > 0 &&
                                ar.height > 0
                            ) {
                                frame.hitTest(
                                    ar.width / 2f,
                                    ar.height / 2f
                                ).firstOrNull { hit ->
                                    val plane = hit.trackable as? Plane

                                    plane != null &&
                                            plane.type ==
                                            Plane.Type.HORIZONTAL_UPWARD_FACING &&
                                            plane.isPoseInPolygon(hit.hitPose)
                                }
                            } else {
                                null
                            }

                        val ready =
                            placementHit != null &&
                                    modelNode != null

                        placeButton?.isEnabled = ready

                        statusText?.text =
                            if (ready) {
                                "Superfície encontrada. Toque em Posicionar."
                            } else {
                                "Mova o aparelho devagar sobre uma superfície."
                            }
                    }
                }
            }

            ar.lifecycle = viewLifecycleOwner.lifecycle

            host.addView(ar, fullSize())

            startArWatchdog(expected)
            loadModel()

        } catch (_: Exception) {
            startPreview(useCamera = true)
        }
    }

    /**
     * Troca automaticamente quando o ARCore não consegue rastrear.
     * Conta somente o tempo em que a tela está em primeiro plano.
     * A ausência de uma superfície, sozinha, não provoca a troca.
     */
    private fun startArWatchdog(expected: Int) {
        arWatchdogJob?.cancel()

        arWatchdogJob = viewLifecycleOwner.lifecycleScope.launch {
            var withoutTrackingMs = 0L
            var lastTime = SystemClock.elapsedRealtime()

            while (isActive) {
                delay(500L)

                if (
                    container == null ||
                    expected != generation ||
                    mode != Mode.AR
                ) {
                    return@launch
                }

                val now = SystemClock.elapsedRealtime()
                val elapsed = now - lastTime
                lastTime = now

                val resumed = viewLifecycleOwner.lifecycle
                    .currentState.isAtLeast(Lifecycle.State.RESUMED)

                if (!resumed || arTracking) {
                    withoutTrackingMs = 0L
                } else {
                    withoutTrackingMs += elapsed
                }

                if (withoutTrackingMs >= AR_TIMEOUT_MS) {
                    startPreview(useCamera = true)
                    return@launch
                }
            }
        }
    }

    private fun startPreview(useCamera: Boolean) {
        val host = container ?: return

        clearScene()

        mode = if (useCamera) Mode.CAMERA else Mode.STATIC

        placeButton?.apply {
            text = "Centralizar"
            isEnabled = false
        }

        statusText?.text = if (useCamera) {
            "Modelo sobre a câmera, sem fixação no ambiente."
        } else {
            "Visualização 3D sem câmera."
        }

        host.setBackgroundColor(Color.rgb(45, 55, 65))

        val cameraView = if (useCamera) {
            PreviewView(requireContext()).apply {
                implementationMode =
                    PreviewView.ImplementationMode.COMPATIBLE

                scaleType = PreviewView.ScaleType.FILL_CENTER

                host.addView(this, fullSize())
            }
        } else {
            null
        }

        try {
            val scene = SceneView(
                context = requireContext(),
                isOpaque = !useCamera
            )

            scene.lifecycle = viewLifecycleOwner.lifecycle
            scene.cameraNode.position = Position(0f, 0f, 3f)
            scene.cameraNode.lookAt(Position(0f, 0f, 0f))

            sceneView = scene

            host.addView(scene, fullSize())

            loadModel()

            if (cameraView != null) {
                openCamera(cameraView)
            }
        } catch (_: Exception) {
            statusText?.text = "Não foi possível iniciar a cena 3D."
        }
    }

    private fun openCamera(previewView: PreviewView) {
        val context = context ?: return

        val expected = generation
        val owner = viewLifecycleOwner

        // O prazo também cobre a obtenção do CameraProvider.
        startCameraWatchdog(expected)

        try {
            val future = ProcessCameraProvider.getInstance(context)

            future.addListener({
                if (
                    container == null ||
                    expected != generation ||
                    mode != Mode.CAMERA
                ) {
                    return@addListener
                }

                try {
                    val provider = future.get()

                    val selector = when {
                        provider.hasCamera(
                            CameraSelector.DEFAULT_BACK_CAMERA
                        ) -> CameraSelector.DEFAULT_BACK_CAMERA

                        provider.hasCamera(
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        ) -> CameraSelector.DEFAULT_FRONT_CAMERA

                        else -> {
                            startPreview(useCamera = false)
                            return@addListener
                        }
                    }

                    val preview = Preview.Builder().build()

                    preview.setSurfaceProvider(
                        previewView.surfaceProvider
                    )

                    cameraProvider = provider
                    cameraPreview = preview

                    previewView.previewStreamState.observe(owner) { state ->
                        if (
                            expected == generation &&
                            mode == Mode.CAMERA
                        ) {
                            cameraStreaming =
                                state == PreviewView.StreamState.STREAMING
                        }
                    }

                    provider.bindToLifecycle(
                        owner,
                        selector,
                        preview
                    )

                } catch (_: Exception) {
                    if (
                        expected == generation &&
                        container != null
                    ) {
                        startPreview(useCamera = false)
                    }
                }
            }, ContextCompat.getMainExecutor(context))

        } catch (_: Exception) {
            if (
                expected == generation &&
                container != null
            ) {
                startPreview(useCamera = false)
            }
        }
    }

    private fun startCameraWatchdog(expected: Int) {
        cameraWatchdogJob?.cancel()

        cameraWatchdogJob = viewLifecycleOwner.lifecycleScope.launch {
            var withoutCameraMs = 0L
            var lastTime = SystemClock.elapsedRealtime()

            while (isActive) {
                delay(500L)

                if (
                    container == null ||
                    expected != generation ||
                    mode != Mode.CAMERA
                ) {
                    return@launch
                }

                val now = SystemClock.elapsedRealtime()
                val elapsed = now - lastTime
                lastTime = now

                val resumed = viewLifecycleOwner.lifecycle
                    .currentState.isAtLeast(Lifecycle.State.RESUMED)

                if (!resumed || cameraStreaming) {
                    withoutCameraMs = 0L
                } else {
                    withoutCameraMs += elapsed
                }

                if (withoutCameraMs >= CAMERA_TIMEOUT_MS) {
                    startPreview(useCamera = false)
                    return@launch
                }
            }
        }
    }

    private fun loadModel() {
        if (gameViewModel.jogoEncerrado) return

        val scene = sceneView ?: return
        val location = modelLocation(currentModelFile)

        if (location == null) {
            statusText?.text =
                "Modelo não encontrado: $currentModelFile"

            placeButton?.isEnabled = false
            return
        }

        loadJob?.cancel()
        removeModel()

        val expected = generation
        val expectedModel = ++modelGeneration
        val isAr = mode == Mode.AR
        val fileName = currentModelFile

        placeButton?.isEnabled = false

        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val instance =
                    scene.modelLoader.loadModelInstance(location)

                if (
                    expected != generation ||
                    expectedModel != modelGeneration ||
                    sceneView !== scene
                ) {
                    return@launch
                }

                if (instance == null) {
                    statusText?.text = "Não foi possível abrir o modelo."
                    return@launch
                }

                val node = ModelNode(
                    modelInstance = instance,
                    scaleToUnits = if (isAr) 0.5f else 1.5f,
                    centerOrigin = Position(0f, 0f, 0f)
                )

                node.isEditable = true
                modelNode = node

                if (!isAr) {
                    scene.addChildNode(node)
                    placeButton?.isEnabled = true
                }

            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (
                    expected == generation &&
                    expectedModel == modelGeneration
                ) {
                    statusText?.text =
                        "Erro ao carregar: $fileName"
                }
            }
        }
    }

    private fun placeModel() {
        if (gameViewModel.jogoEncerrado) return

        val ar = arView ?: return

        if (anchorNode != null) {
            loadModel()
            return
        }

        val hit = placementHit ?: return
        val model = modelNode ?: return

        try {
            val anchor = AnchorNode(
                engine = ar.engine,
                anchor = hit.createAnchor()
            )

            anchor.addChildNode(model)
            ar.addChildNode(anchor)

            anchorNode = anchor
            placementHit = null

            placeButton?.apply {
                text = "Reposicionar"
                isEnabled = true
            }

            statusText?.text = "Objeto posicionado no ambiente."

        } catch (_: Exception) {
            statusText?.text =
                "Não foi possível posicionar. Tente outra superfície."
        }
    }

    private fun modelLocation(fileName: String): String? {
        val context = context ?: return null

        try {
            context.assets.open(fileName).use { }
            return fileName
        } catch (_: Exception) {
            // Procura no armazenamento interno.
        }

        val file = File(context.filesDir, fileName)

        return if (file.isFile) {
            Uri.fromFile(file).toString()
        } else {
            null
        }
    }

    private fun removeModel() {
        val scene = sceneView

        modelNode?.let { model ->
            runCatching {
                anchorNode?.removeChildNode(model)
                scene?.removeChildNode(model)
                model.destroy()
            }
        }

        modelNode = null

        anchorNode?.let { anchor ->
            runCatching {
                scene?.removeChildNode(anchor)
                anchor.anchor.detach()
                anchor.destroy()
            }
        }

        anchorNode = null
        placementHit = null

        if (mode == Mode.AR) {
            placeButton?.text = "Posicionar"
        }
    }

    private fun clearScene() {
        limparAlvos()
        ultimaPoseCamera = null

        generation++
        modelGeneration++

        arWatchdogJob?.cancel()
        arWatchdogJob = null

        cameraWatchdogJob?.cancel()
        cameraWatchdogJob = null

        loadJob?.cancel()
        loadJob = null

        cameraPreview?.let { preview ->
            runCatching {
                cameraProvider?.unbind(preview)
            }
        }

        cameraPreview = null
        cameraProvider = null

        arTracking = false
        cameraStreaming = false

        removeModel()

        sceneView?.let { scene ->
            runCatching {
                scene.lifecycle = null
                scene.destroy()
            }
        }

        sceneView = null
        arView = null

        container?.removeAllViews()
    }

    private fun fullSize() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    override fun onDestroyView() {
        spawnJob?.cancel()
        spawnJob = null

        rulesDialog?.dismiss()
        rulesDialog = null

        limparAlvos()
        stopAmbientSound()

        scoreText = null
        livesText = null

        availabilityJob?.cancel()
        availabilityJob = null

        clearScene()

        overlay?.let {
            (it.parent as? ViewGroup)?.removeView(it)
        }

        overlay = null
        statusText = null
        placeButton = null
        container = null

        pendingAr = false
        mode = Mode.CHECKING

        super.onDestroyView()
    }
}