package com.ifpr.androidapptemplatear.ui

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel

class GameViewModel : ViewModel() {
    companion object {
        const val VIDAS_INICIAIS = 3
        const val INTERVALO_DANO_MS = 1000L
    }

    private val _vidas = MutableLiveData(VIDAS_INICIAIS)
    val vidas: LiveData<Int> get() = _vidas

    private val _pontos = MutableLiveData(0)
    val pontos: LiveData<Int> get() = _pontos

    var jogoIniciado = false
        private set

    var jogoEncerrado = false
        private set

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
