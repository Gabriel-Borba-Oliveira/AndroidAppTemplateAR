package com.ifpr.androidapptemplatear.ui

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel

/**
 * Guarda o estado da partida (vidas, pontos e se o jogo acabou).
 *
 * Como o ViewModel sobrevive à rotação da tela, girar o celular
 * NÃO devolve as vidas perdidas. Ao jogar novamente, uma nova
 * MainActivity é criada e este ViewModel nasce zerado:
 * 3 vidas, 0 pontos e jogoEncerrado = false.
 */
class GameViewModel : ViewModel() {

    companion object {
        const val VIDAS_INICIAIS = 3
        const val INTERVALO_DANO_MS = 1000L
    }

    private val _vidas = MutableLiveData(VIDAS_INICIAIS)
    val vidas: LiveData<Int> get() = _vidas

    private val _pontos = MutableLiveData(0)
    val pontos: LiveData<Int> get() = _pontos

    /** Vira true quando o jogador toca em "Começar" na tela de regras. */
    var jogoIniciado = false
        private set

    /** Impede qualquer ação depois da derrota. */
    var jogoEncerrado = false
        private set

    /** Instante (elapsedRealtime) do último dano, para o intervalo de 1 s. */
    private var ultimoDano: Long? = null

    val vidasRestantes: Int get() = _vidas.value ?: 0
    val pontosAtuais: Int get() = _pontos.value ?: 0

    fun iniciar() {
        jogoIniciado = true
    }

    fun adicionarPonto() {
        if (jogoEncerrado) return
        _pontos.value = pontosAtuais + 1
    }

    /**
     * Retira uma vida, respeitando o intervalo entre danos.
     * Retorna true somente se a vida foi realmente retirada.
     */
    fun registrarDano(agora: Long): Boolean {
        if (jogoEncerrado) return false

        val anterior = ultimoDano
        if (anterior != null && agora - anterior < INTERVALO_DANO_MS) {
            return false
        }

        ultimoDano = agora
        _vidas.value = (vidasRestantes - 1).coerceAtLeast(0)
        return true
    }

    fun encerrar() {
        jogoEncerrado = true
    }
}
