package org.example.alarmclient

import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.util.UUID
import java.util.concurrent.Executors

class ClientActivity : ComponentActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val client by lazy { AlarmClient(this, packageName == "org.example.alarmclient.qa") }
    private lateinit var result: TextView
    private val grant = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        result.text = if (it.resultCode == RESULT_OK) "Autorizzata" else "Richiesta annullata"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getPreferences(MODE_PRIVATE)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 120, 48, 120)
        }
        result = TextView(this).apply {
            textSize = 20f
            text = if (packageName.endsWith(".qa")) "Alarms Everywhere QA · API v1" else "Alarms Everywhere · API v1"
        }
        layout.addView(result)
        fun button(label: String, block: () -> Unit) {
            layout.addView(Button(this).apply { text = label; setOnClickListener { block() } },
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        button("Richiedi accesso") {
            runCatching { grant.launch(client.authorization()) }.onFailure { result.text = "Installa Alarms Everywhere" }
        }
        fun send(action: String, seconds: Long? = null) {
            if (action == "create" || action == "fire")
                prefs.edit().putString("request", UUID.randomUUID().toString()).apply()
            val id = prefs.getString("request", null) ?: return
            executor.execute {
                val state = runCatching {
                    client.call(action, id, "Prova API", seconds?.let { System.currentTimeMillis() + it * 1000 })
                        .getString("state")
                }.getOrNull()
                runOnUiThread { result.text = state ?: "Servizio non disponibile" }
            }
        }
        button("Programma tra 90 secondi") { send("create", 90) }
        button("Sposta tra 3 minuti") { send("update", 180) }
        button("Leggi stato") { send("status") }
        button("Cancella futura") { send("cancel") }
        button("Fai suonare adesso") { send("fire") }
        button("Arresta") { send("stop") }
        setContentView(ScrollView(this).apply { addView(layout) })
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }
}
