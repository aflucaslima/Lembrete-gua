package com.lembrete.agua

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Configurações e registro do dia, guardados no próprio celular. */
object Prefs {
    fun of(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("agua", Context.MODE_PRIVATE)

    fun ativo(ctx: Context) = of(ctx).getBoolean("ativo", false)
    fun inicio(ctx: Context) = of(ctx).getInt("inicio", 8 * 60)      // minutos desde 00:00
    fun fim(ctx: Context) = of(ctx).getInt("fim", 22 * 60)
    fun intervalo(ctx: Context) = of(ctx).getInt("intervalo", 60)    // minutos
    fun dias(ctx: Context) = of(ctx).getInt("dias", 0b1111111)       // bit 0 = domingo ... bit 6 = sábado
    fun meta(ctx: Context) = of(ctx).getInt("meta", 2000)
    fun copo(ctx: Context) = of(ctx).getInt("copo", 250)

    fun hhmm(min: Int) = String.format(Locale.US, "%02d:%02d", min / 60, min % 60)
}

/** Contagem de água do dia. Zera sozinha quando o dia muda. */
object Agua {
    private fun hoje() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun garanteHoje(ctx: Context) {
        val p = Prefs.of(ctx)
        if (p.getString("data", "") != hoje()) {
            p.edit().putString("data", hoje()).putString("registro", "").apply()
        }
    }

    /** Lista de pares (hora, ml) bebidos hoje. */
    fun registro(ctx: Context): List<Pair<String, Int>> {
        garanteHoje(ctx)
        val s = Prefs.of(ctx).getString("registro", "") ?: ""
        if (s.isBlank()) return emptyList()
        return s.split(";").mapNotNull {
            val partes = it.split("|")
            if (partes.size == 2) partes[0] to (partes[1].toIntOrNull() ?: 0) else null
        }
    }

    fun total(ctx: Context) = registro(ctx).sumOf { it.second }

    fun bebi(ctx: Context, ml: Int = Prefs.copo(ctx)) {
        val hora = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val lista = registro(ctx) + (hora to ml)
        salvar(ctx, lista)
        Agendador.registrarCopo(ctx)
    }

    fun desfazer(ctx: Context) {
        val lista = registro(ctx)
        if (lista.isNotEmpty()) {
            salvar(ctx, lista.dropLast(1))
            // Desfazer só remove o copo da contagem; o próximo aviso continua como está
        }
    }

    private fun salvar(ctx: Context, lista: List<Pair<String, Int>>) {
        Prefs.of(ctx).edit()
            .putString("data", hoje())
            .putString("registro", lista.joinToString(";") { "${it.first}|${it.second}" })
            .apply()
    }
}

/** Calcula e agenda o próximo lembrete com o AlarmManager (funciona com o app fechado). */
object Agendador {
    private const val REQ = 1001

    /** Marca o momento a partir do qual o próximo intervalo começa a contar. */
    fun reiniciarContagem(ctx: Context, momento: Long = System.currentTimeMillis()) {
        Prefs.of(ctx).edit().putLong("ancora", momento).apply()
    }

    /**
     * Próximo lembrete = último "Bebi" (ou último aviso, se você não bebeu) + intervalo.
     * Se cair fora do horário ou num dia desmarcado, vai para o início do próximo dia permitido.
     */
    fun proximo(ctx: Context, agora: Long = System.currentTimeMillis()): Long? {
        val inicio = Prefs.inicio(ctx)
        val fim = Prefs.fim(ctx)
        val passo = Prefs.intervalo(ctx).coerceAtLeast(5)
        val dias = Prefs.dias(ctx)
        if (dias == 0 || fim < inicio) return null

        val ancora = Prefs.of(ctx).getLong("ancora", 0L).let { if (it <= 0L) agora else it }
        var alvo = ancora + passo * 60_000L
        // Aviso perdido (celular desligado, por exemplo): avisa daqui a 1 minuto
        if (alvo <= agora) alvo = agora + 60_000L
        return ajustarAoHorario(alvo, inicio, fim, dias)
    }

    private fun ajustarAoHorario(alvo: Long, inicio: Int, fim: Int, dias: Int): Long? {
        val c = Calendar.getInstance().apply { timeInMillis = alvo }
        for (d in 0..7) {
            val bit = c.get(Calendar.DAY_OF_WEEK) - 1 // domingo = 0
            val diaOk = (dias and (1 shl bit)) != 0
            val minuto = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
            if (diaOk && d == 0 && minuto in inicio..fim) return c.timeInMillis
            if (diaOk && (d > 0 || minuto < inicio)) {
                c.set(Calendar.HOUR_OF_DAY, inicio / 60)
                c.set(Calendar.MINUTE, inicio % 60)
                c.set(Calendar.SECOND, 0)
                c.set(Calendar.MILLISECOND, 0)
                return c.timeInMillis
            }
            // Passa para o começo do dia seguinte
            c.add(Calendar.DAY_OF_YEAR, 1)
            c.set(Calendar.HOUR_OF_DAY, 0)
            c.set(Calendar.MINUTE, 0)
        }
        return null
    }

    /** Bebeu água: a contagem do intervalo recomeça agora. */
    fun registrarCopo(ctx: Context) {
        reiniciarContagem(ctx)
        agendar(ctx)
    }

    private fun intent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, REQ, Intent(ctx, LembreteReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun podeExato(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    fun agendar(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = intent(ctx)
        am.cancel(pi)
        if (!Prefs.ativo(ctx)) {
            Prefs.of(ctx).edit().putLong("proximo", 0L).apply()
            return
        }
        val t = proximo(ctx)
        Prefs.of(ctx).edit().putLong("proximo", t ?: 0L).apply()
        if (t == null) return
        try {
            if (podeExato(ctx)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        }
    }
}

/** Cria e mostra a notificação. */
object Aviso {
    const val CANAL = "lembrete_agua"
    const val ID = 7

    fun criarCanal(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val canal = NotificationChannel(CANAL, "Lembretes de água", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Avisa quando é hora de beber água"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 150, 250)
        }
        nm.createNotificationChannel(canal)
    }

    fun permitido(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun mostrar(ctx: Context) {
        if (!permitido(ctx)) return
        criarCanal(ctx)
        val copo = Prefs.copo(ctx)
        val total = Agua.total(ctx)
        val meta = Prefs.meta(ctx)

        val abrir = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val bebi = PendingIntent.getBroadcast(
            ctx, 2, Intent(ctx, BebiReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val acao = Notification.Action.Builder(
            Icon.createWithResource(ctx, R.drawable.ic_gota), "Bebi $copo ml", bebi
        ).build()

        val n = Notification.Builder(ctx, CANAL)
            .setSmallIcon(R.drawable.ic_gota)
            .setContentTitle("Hora de beber água 💧")
            .setContentText("Que tal um copo de $copo ml? Hoje: $total de $meta ml")
            .setContentIntent(abrir)
            .addAction(acao)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()

        ctx.getSystemService(NotificationManager::class.java).notify(ID, n)
    }
}

/** Dispara no horário do lembrete: mostra o aviso e agenda o próximo. */
class LembreteReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Aviso.mostrar(ctx)
        // Se você não beber, o próximo aviso vem um intervalo depois deste
        Agendador.reiniciarContagem(ctx)
        Agendador.agendar(ctx)
    }
}

/** Botão "Bebi" dentro da notificação. */
class BebiReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Agua.bebi(ctx)
        ctx.getSystemService(NotificationManager::class.java).cancel(Aviso.ID)
    }
}

/** Reagenda depois de reiniciar o celular, atualizar o app ou mudar o relógio. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Agendador.agendar(ctx)
    }
}
