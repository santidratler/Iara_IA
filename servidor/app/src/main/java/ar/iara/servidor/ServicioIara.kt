package ar.iara.servidor

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URL

/**
 * El corazón del servidor: corre siempre (con una notificación fija), avisa "estoy vivo" a Firebase,
 * obedece la parada a distancia, cuida la batería y se fija si hay versión nueva.
 */
class ServicioIara : Service() {
    companion object {
        const val CANAL = "servidor"
        const val ID_NOTI = 1
        const val ACCION_PARAR = "parar"
        const val ACCION_REANUDAR = "reanudar"
        const val ACCION_REINICIAR = "reiniciar"
        @Volatile var instancia: ServicioIara? = null

        fun iniciar(ctx: Context, accion: String? = null) {
            val i = Intent(ctx, ServicioIara::class.java).apply { accion?.let { action = it } }
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }

    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Acá van a correr los agentes (Fase 2). "Parar todo" los corta a todos de una. */
    val trabajos = SupervisorJob()
    private var bucle: Job? = null
    private var bucleAg: Job? = null
    private lateinit var agentes: Agentes
    private var traba: PowerManager.WakeLock? = null
    private lateinit var nube: Nube
    lateinit var boveda: Boveda
    private var ultimaOrden = 0L
    private var ultimaRevisionVersion = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instancia = this
        boveda = Boveda(this); Registro.iniciar(boveda)
        nube = Nube(this)
        agentes = Agentes(nube, boveda)
        ultimaOrden = Cripto.leer(this, "ultima_orden")?.toLongOrNull() ?: 0L
        Estado.paradoManual = Cripto.leer(this, "parado_manual") == "1"
        crearCanal()
        val noti = notificacion("Arrancando…")
        if (Build.VERSION.SDK_INT >= 34) ServiceCompat.startForeground(this, ID_NOTI, noti, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID_NOTI, noti)
        traba = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IaraServidor::latido").apply { setReferenceCounted(false); acquire() }
        Estado.inicio = System.currentTimeMillis()
        Registro.anotar("▶️ Servidor encendido (versión ${BuildConfigVersion.nombre(this)})")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACCION_PARAR -> pararTodo("desde el celu")
            ACCION_REANUDAR -> reanudar("desde el celu")
            ACCION_REINICIAR -> { reiniciar("desde el celu"); return START_STICKY }
        }
        if (bucle?.isActive != true) bucle = alcance.launch { latir() }
        if (bucleAg?.isActive != true) bucleAg = alcance.launch { revisarAgentes() }
        return START_STICKY
    }

    override fun onDestroy() {
        Registro.anotar("⏹️ Servicio detenido por Android o por reinicio")
        trabajos.cancel(); alcance.cancel()
        try { traba?.release() } catch (e: Exception) {}
        instancia = null
        super.onDestroy()
    }

    // ---------- Botones grandes ----------
    fun pararTodo(desde: String) {
        trabajos.cancelChildren()                       // corta cualquier agente que esté corriendo
        Estado.agentesCorriendo = 0; Estado.agentesEsperando = 0
        Estado.paradoManual = true; Cripto.guardar(this, "parado_manual", "1")
        Estado.modo = "parado"
        Registro.anotar("🛑 PARADA TOTAL ($desde): se cortaron todos los agentes")
        alcance.launch { enviarLatido() }
        actualizarNoti()
    }

    fun reanudar(desde: String) {
        Estado.paradoManual = false; Cripto.guardar(this, "parado_manual", null)
        Registro.anotar("▶️ Reanudado ($desde)")
        alcance.launch { enviarLatido() }
        actualizarNoti()
    }

    fun reiniciar(desde: String) {
        Registro.anotar("🔄 Reinicio ($desde)")
        trabajos.cancelChildren()
        bucle?.cancel()
        bucle = alcance.launch { delay(1500); Estado.inicio = System.currentTimeMillis(); latir() }
    }

    // ---------- Agentes: de a uno, cada 15 segundos se fija si hay algo para hacer ----------
    private suspend fun revisarAgentes() {
        delay(5000)
        while (alcance.isActive) {
            try { if (Estado.internet && !Estado.paradoManual) agentes.revisar(alcance, trabajos) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e }
            delay(15_000)
        }
    }

    // ---------- El latido ----------
    private suspend fun latir() {
        while (alcance.isActive) {
            medir()
            decidirModo()
            enviarLatido()
            revisarOrdenes()
            if (System.currentTimeMillis() - ultimaRevisionVersion > 6 * 3600_000L) revisarVersion()
            actualizarNoti()
            delay(Config.LATIDO_SEG * 1000)
        }
    }

    private fun medir() {
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (b != null) {
            val nivel = b.getIntExtra(BatteryManager.EXTRA_LEVEL, 0); val escala = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            Estado.bateria = if (escala > 0) nivel * 100 / escala else nivel
            Estado.cargando = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            Estado.temperatura = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0
        }
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val cap = cm.getNetworkCapabilities(cm.activeNetwork)
        Estado.wifi = cap?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        Estado.internet = cap?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val mi = ActivityManager.MemoryInfo(); (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        Estado.ramLibreMb = mi.availMem / (1024 * 1024); Estado.ramTotalMb = mi.totalMem / (1024 * 1024)
    }

    /** Protector de batería y parada total. */
    private fun decidirModo() {
        val antes = Estado.modo
        Estado.modo = when {
            Estado.paradoManual -> "parado"
            Estado.temperatura >= Config.TEMP_MAX || (antes == "pausado_calor" && Estado.temperatura > Config.TEMP_OK) -> "pausado_calor"
            !Estado.cargando && Estado.bateria < Config.BATERIA_MIN -> "pausado_bateria"
            !Estado.internet -> "sin_internet"
            else -> "activo"
        }
        if (Estado.modo != antes) {
            Registro.anotar("Estado: ${Estado.textoModo()}  (batería ${Estado.bateria}%${if (Estado.cargando) " enchufado" else ""}, ${Estado.temperatura} °C)")
            if (Estado.modo.startsWith("pausado")) trabajos.cancelChildren()   // en pausa no corre ningún agente
        }
    }

    private fun enviarLatido() {
        if (!Estado.internet) return
        val b = boveda
        try {
            nube.escribir("servidor/estado", mapOf(
                "vivo" to System.currentTimeMillis(),
                "modo" to Estado.modo,
                "version" to BuildConfigVersion.nombre(this),
                "bateria" to Estado.bateria, "cargando" to Estado.cargando, "temperatura" to Estado.temperatura,
                "wifi" to Estado.wifi, "ramLibreMb" to Estado.ramLibreMb, "ramTotalMb" to Estado.ramTotalMb,
                "encendidoDesde" to Estado.inicio,
                "agentesCorriendo" to Estado.agentesCorriendo, "agentesEsperando" to Estado.agentesEsperando,
                "almacenamiento" to Config.CUOTAS_GB.keys.associateWith { b.usado(it) } + mapOf("total" to b.usadoTotal(), "libreCelu" to b.libreCelu(), "limite" to Config.CUOTAS_GB.values.sum() * Config.GB)
            ))
            if (Estado.errorLatido.isNotEmpty()) Registro.anotar("✅ Conexión con Firebase recuperada")
            Estado.ultimoLatido = System.currentTimeMillis(); Estado.errorLatido = ""
        } catch (e: Exception) {
            if (Estado.errorLatido != e.message) Registro.anotar("⚠️ No pude avisar a Firebase: ${e.message}")
            Estado.errorLatido = e.message ?: "error"
        }
    }

    /** Parada / reanudar / reinicio a distancia, desde el panel de staff de Iara. */
    private fun revisarOrdenes() {
        if (!Estado.internet) return
        try {
            val c = nube.leer("servidor/control") ?: return
            val fecha = (c["fecha"] as? Long) ?: (c["fecha"] as? Double)?.toLong() ?: return
            if (fecha <= ultimaOrden) return
            ultimaOrden = fecha; Cripto.guardar(this, "ultima_orden", fecha.toString())
            val quien = (c["quien"] as? String)?.let { "desde Iara, $it" } ?: "desde Iara"
            when (c["orden"]) {
                "parar" -> pararTodo(quien)
                "reanudar" -> reanudar(quien)
                "reiniciar" -> reiniciar(quien)
            }
            nube.escribir("servidor/control", mapOf("atendida" to System.currentTimeMillis()))
        } catch (e: Exception) { /* se reintenta en el próximo latido */ }
    }

    private fun revisarVersion() {
        ultimaRevisionVersion = System.currentTimeMillis()
        try {
            val j = JSONObject(URL(Config.URL_VERSION + "?t=" + System.currentTimeMillis()).readText())
            val nueva = j.getInt("versionCode")
            if (nueva > BuildConfigVersion.codigo(this)) {
                if (Estado.hayActualizacion == null) Registro.anotar("⬆️ Hay una versión nueva del servidor: ${j.optString("versionName")}")
                Estado.hayActualizacion = j.optString("versionName", nueva.toString()); Estado.urlActualizacion = j.getString("apk")
            }
        } catch (e: Exception) {}
    }

    // ---------- Notificación fija ----------
    private fun crearCanal() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CANAL, "Servidor de Iara", NotificationManager.IMPORTANCE_LOW).apply { description = "Muestra que el servidor está prendido" })
        }
    }

    private fun notificacion(texto: String): Notification {
        val abrir = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_iara)
            .setContentTitle("Servidor de Iara")
            .setContentText(texto)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(abrir)
            .build()
    }

    private fun actualizarNoti() {
        val extra = if (Estado.hayActualizacion != null) " · ⬆️ versión nueva" else ""
        getSystemService(NotificationManager::class.java).notify(ID_NOTI, notificacion("${Estado.textoModo()} · ${Estado.bateria}% · ${Estado.temperatura} °C$extra"))
    }
}

/** La versión instalada (sin depender de BuildConfig). */
object BuildConfigVersion {
    fun codigo(ctx: Context): Long = ctx.packageManager.getPackageInfo(ctx.packageName, 0).let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong() }
    fun nombre(ctx: Context): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
}
