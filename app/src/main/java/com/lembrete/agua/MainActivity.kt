package com.lembrete.agua

import android.app.Activity
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class MainActivity : Activity() {

    private val nomesIntervalo = listOf("15 min", "30 min", "45 min", "1 hora", "1h30", "2 horas", "3 horas")
    private val valoresIntervalo = listOf(15, 30, 45, 60, 90, 120, 180)
    private val nomesDias = listOf("D", "S", "T", "Q", "Q", "S", "S") // domingo a sábado

    private lateinit var tvBebido: TextView
    private lateinit var tvMeta: TextView
    private lateinit var barra: ProgressBar
    private lateinit var tvProximo: TextView
    private lateinit var btBebi: Button
    private lateinit var swAtivo: Switch
    private lateinit var btInicio: Button
    private lateinit var btFim: Button
    private lateinit var spIntervalo: Spinner
    private lateinit var caixaDias: LinearLayout
    private lateinit var etMeta: EditText
    private lateinit var etCopo: EditText
    private lateinit var btPontual: Button
    private lateinit var tvStatus: TextView
    private lateinit var tvHistorico: TextView

    private val relogio = Handler(Looper.getMainLooper())
    private val tique = object : Runnable {
        override fun run() {
            atualizar()
            relogio.postDelayed(this, 30_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Aviso.criarCanal(this)

        tvBebido = findViewById(R.id.tvBebido)
        tvMeta = findViewById(R.id.tvMeta)
        barra = findViewById(R.id.barra)
        tvProximo = findViewById(R.id.tvProximo)
        btBebi = findViewById(R.id.btBebi)
        swAtivo = findViewById(R.id.swAtivo)
        btInicio = findViewById(R.id.btInicio)
        btFim = findViewById(R.id.btFim)
        spIntervalo = findViewById(R.id.spIntervalo)
        caixaDias = findViewById(R.id.caixaDias)
        etMeta = findViewById(R.id.etMeta)
        etCopo = findViewById(R.id.etCopo)
        btPontual = findViewById(R.id.btPontual)
        tvStatus = findViewById(R.id.tvStatus)
        tvHistorico = findViewById(R.id.tvHistorico)

        val p = Prefs.of(this)

        // Botões de água
        btBebi.setOnClickListener {
            Agua.bebi(this)
            atualizar()
            val prox = Prefs.of(this).getLong("proximo", 0L)
            if (Prefs.ativo(this) && prox > 0L) {
                val hora = SimpleDateFormat("HH:mm", Locale.US).format(java.util.Date(prox))
                Toast.makeText(this, "Boa! Próximo lembrete às $hora", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.btDesfazer).setOnClickListener { Agua.desfazer(this); atualizar() }

        // Liga/desliga
        swAtivo.isChecked = Prefs.ativo(this)
        swAtivo.setOnCheckedChangeListener { _, ligado ->
            p.edit().putBoolean("ativo", ligado).apply()
            if (ligado) {
                p.edit().putLong("pularAte", 0L).putBoolean("pendente", false).apply()
                pedirPermissao()
            }
            reagendar()
        }

        // Horários
        btInicio.setOnClickListener { escolherHora("inicio", Prefs.inicio(this)) }
        btFim.setOnClickListener { escolherHora("fim", Prefs.fim(this)) }

        // Intervalo
        spIntervalo.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, nomesIntervalo)
        val idx = valoresIntervalo.indexOf(Prefs.intervalo(this)).let { if (it < 0) 3 else it }
        spIntervalo.setSelection(idx, false)
        spIntervalo.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (valoresIntervalo[pos] != Prefs.intervalo(this@MainActivity)) {
                    p.edit().putInt("intervalo", valoresIntervalo[pos]).apply()
                    reagendar()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Dias da semana
        val dias = Prefs.dias(this)
        for (i in 0..6) {
            val cb = CheckBox(this).apply {
                text = nomesDias[i]
                textSize = 15f
                isChecked = (dias and (1 shl i)) != 0
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnCheckedChangeListener { _, marcado ->
                    val atual = Prefs.dias(this@MainActivity)
                    val novo = if (marcado) atual or (1 shl i) else atual and (1 shl i).inv()
                    p.edit().putInt("dias", novo).apply()
                    reagendar()
                }
            }
            caixaDias.addView(cb)
        }

        // Meta e copo
        etMeta.setText(Prefs.meta(this).toString())
        etCopo.setText(Prefs.copo(this).toString())
        etMeta.addTextChangedListener(observador { v ->
            if (v in 100..20000) { p.edit().putInt("meta", v).apply(); atualizar() }
        })
        etCopo.addTextChangedListener(observador { v ->
            if (v in 10..3000) { p.edit().putInt("copo", v).apply(); atualizar() }
        })

        // Avisos
        findViewById<Button>(R.id.btTestar).setOnClickListener {
            pedirPermissao()
            Aviso.mostrar(this)
            atualizar()
        }
        btPontual.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    startActivity(
                        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
                    )
                } catch (e: Exception) { }
            }
        }

        reagendar()
    }

    override fun onResume() {
        super.onResume()
        reagendar()
        relogio.post(tique)
    }

    override fun onPause() {
        super.onPause()
        relogio.removeCallbacks(tique)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        atualizar()
    }

    private fun pedirPermissao() {
        if (Build.VERSION.SDK_INT >= 33 && !Aviso.permitido(this)) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun escolherHora(chave: String, atual: Int) {
        TimePickerDialog(this, { _, h, m ->
            Prefs.of(this).edit().putInt(chave, h * 60 + m).apply()
            reagendar()
        }, atual / 60, atual % 60, true).show()
    }

    private fun observador(aoMudar: (Int) -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) {
            s?.toString()?.toIntOrNull()?.let(aoMudar)
        }
    }

    private fun reagendar() {
        Agendador.agendar(this)
        atualizar()
    }

    private fun atualizar() {
        val total = Agua.total(this)
        val meta = Prefs.meta(this)
        val pct = if (meta > 0) (total * 100 / meta).coerceAtMost(100) else 0
        tvBebido.text = "$total ml"
        tvMeta.text = "de $meta ml hoje · $pct%"
        barra.progress = pct
        btBebi.text = "+ Bebi ${Prefs.copo(this)} ml"

        btInicio.text = "Das ${Prefs.hhmm(Prefs.inicio(this))}"
        btFim.text = "Até ${Prefs.hhmm(Prefs.fim(this))}"

        // Próximo lembrete
        val prox = Prefs.of(this).getLong("proximo", 0L)
        tvProximo.text = when {
            !Prefs.ativo(this) -> "Lembretes desligados"
            Prefs.dias(this) == 0 -> "Escolha ao menos um dia da semana"
            Prefs.fim(this) < Prefs.inicio(this) -> "O horário de fim precisa ser depois do início"
            prox == 0L -> "Nenhum lembrete agendado"
            else -> {
                val c = Calendar.getInstance().apply { timeInMillis = prox }
                val hoje = Calendar.getInstance()
                val hora = SimpleDateFormat("HH:mm", Locale.US).format(c.time)
                val dia = if (c.get(Calendar.DAY_OF_YEAR) == hoje.get(Calendar.DAY_OF_YEAR) &&
                    c.get(Calendar.YEAR) == hoje.get(Calendar.YEAR)) "" else
                    " (" + SimpleDateFormat("EEE", Locale("pt", "BR")).format(c.time) + ")"
                val min = ((prox - System.currentTimeMillis()) / 60000).coerceAtLeast(0)
                val falta = if (min < 60) "em $min min" else "em ${min / 60}h ${min % 60}min"
                "Próximo lembrete: $hora$dia\n$falta"
            }
        }

        // Status das permissões
        val exato = Agendador.podeExato(this)
        btPontual.visibility = if (exato) View.GONE else View.VISIBLE
        tvStatus.text = buildString {
            append(if (Aviso.permitido(this@MainActivity)) "✓ Notificações permitidas" else "✗ Notificações bloqueadas — ative ao ligar os lembretes ou nas configurações do Android")
            append("\n")
            append(if (exato) "✓ Avisos no horário exato" else "Os avisos podem atrasar alguns minutos. Toque acima para deixá-los pontuais.")
        }

        // Histórico
        val reg = Agua.registro(this)
        tvHistorico.text = if (reg.isEmpty()) "Nenhum copo registrado ainda."
        else reg.reversed().joinToString("\n") { "${it.first}   —   ${it.second} ml" }
    }
}
