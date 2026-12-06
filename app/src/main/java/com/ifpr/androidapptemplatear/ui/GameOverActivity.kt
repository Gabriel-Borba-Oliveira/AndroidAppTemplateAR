package com.ifpr.androidapptemplatear.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.ifpr.androidapptemplatear.MainActivity

/**
 * Tela exibida quando a partida termina.
 * Recebe o motivo da derrota (e a pontuação) pela Intent.
 */
class GameOverActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val motivo = intent.getStringExtra("motivo")
            ?: "A partida terminou."
        val pontos = intent.getIntExtra("pontos", -1)
        val moedas = intent.getIntExtra("moedas", -1)

        val painel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(20, 20, 28))
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }

        preencherTela(painel, motivo, pontos, moedas)
        setContentView(painel)
    }

    private fun preencherTela(
        painel: LinearLayout,
        motivo: String,
        pontos: Int,
        moedas: Int
    ) {
        painel.addView(TextView(this).apply {
            text = "GAME OVER"
            textSize = 36f
            setTextColor(Color.rgb(255, 82, 82))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        })

        painel.addView(TextView(this).apply {
            text = motivo
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        })

        if (pontos >= 0) {
            painel.addView(TextView(this).apply {
                text = "Pontuação final: $pontos"
                textSize = 18f
                setTextColor(Color.LTGRAY)
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, if (moedas >= 0) 0 else dp(32))
            })
        }

        if (moedas >= 0) {
            painel.addView(TextView(this).apply {
                text = "Moedas coletadas: $moedas"
                textSize = 16f
                setTextColor(Color.LTGRAY)
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, dp(32))
            })
        }

        painel.addView(MaterialButton(this).apply {
            text = "Jogar novamente"
            setOnClickListener {
                // Nova MainActivity = novo GameViewModel = partida zerada.
                startActivity(
                    Intent(this@GameOverActivity, MainActivity::class.java)
                )
                finish()
            }
        })
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}
