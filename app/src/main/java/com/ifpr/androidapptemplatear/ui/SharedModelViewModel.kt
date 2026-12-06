package com.ifpr.androidapptemplatear.ui

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel

class SharedModelViewModel : ViewModel() {
    val selectedModel = MutableLiveData<String>()

    fun selectModel(modelPath: String) {
        selectedModel.value = modelPath
    }

    private val _pontuacao = MutableLiveData(0)
    val pontuacao: LiveData<Int> = _pontuacao

    private val modelosEncontrados = mutableSetOf<String>()

    fun registrarEncontro(arquivo: String): Boolean {
        val novo = modelosEncontrados.add(arquivo)

        if (novo) {
            _pontuacao.value = (_pontuacao.value ?: 0) + 10
        }

        return novo
    }

    fun reiniciarPontuacao() {
        modelosEncontrados.clear()
        _pontuacao.value = 0
    }
}
