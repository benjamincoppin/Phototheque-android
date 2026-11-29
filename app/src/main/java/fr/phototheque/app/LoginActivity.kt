package fr.phototheque.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)
        val server = findViewById<TextInputEditText>(R.id.server)
        val user = findViewById<TextInputEditText>(R.id.username)
        val pass = findViewById<TextInputEditText>(R.id.password)
        val error = findViewById<TextView>(R.id.error)
        val btn = findViewById<MaterialButton>(R.id.btnLogin)
        server.setText(Prefs.serverUrl.removePrefix("https://"))

        btn.setOnClickListener {
            val base = Api.normalizeUrl(server.text?.toString() ?: "")
            val u = user.text?.toString()?.trim() ?: ""
            val p = pass.text?.toString() ?: ""
            if (base.isEmpty() || u.isEmpty() || p.isEmpty()) {
                error.text = "Remplis les trois champs."
                error.visibility = View.VISIBLE
                return@setOnClickListener
            }
            btn.isEnabled = false
            btn.text = "Connexion…"
            error.visibility = View.GONE
            lifecycleScope.launch {
                try {
                    val ping = Api.ping(base)
                    val token = Api.login(base, u, p)
                    Prefs.serverUrl = base
                    Prefs.token = token
                    Prefs.maxChunk = ping.optInt("max_chunk", 1_500_000)
                    if (Prefs.baselineSec < 0) Prefs.baselineSec = MediaRepo.startOfToday()
                    Reminder.schedule(this@LoginActivity)
                    startActivity(Intent(this@LoginActivity, MainActivity::class.java))
                    finish()
                } catch (e: Exception) {
                    error.text = when {
                        e is ApiException -> e.message
                        e is java.net.UnknownHostException -> "Adresse introuvable. Vérifie l’adresse du site."
                        e is javax.net.ssl.SSLException -> "Problème de certificat HTTPS sur le site."
                        else -> "Connexion impossible : " + (e.message ?: e.javaClass.simpleName)
                    }
                    error.visibility = View.VISIBLE
                    btn.isEnabled = true
                    btn.text = "Se connecter"
                }
            }
        }
    }
}
