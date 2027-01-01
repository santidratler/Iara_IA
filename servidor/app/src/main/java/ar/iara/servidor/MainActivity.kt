package ar.iara.servidor

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private val FONDO = Color.parseColor("#0B0D12"); private val PANEL = Color.parseColor("#151924"); private val BORDE = Color.parseColor("#2A3042")
    private val TEXTO = Color.parseColor("#E8EAF2"); private val SUAVE = Color.parseColor("#9AA3B5"); private val ACENTO = Color.parseColor("#8B5CF6")
    private val CIAN = Color.parseColor("#22D3EE"); private val ROJO = Color.parseColor("#EF4444"); private val VERDE = Color.parseColor("#22C55E")
    private val manejador = Handler(Looper.getMainLooper())
    private var desbloqueado = false
    private var salioA = 0L
    private var refresco: Runnable? = null

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)   // no se puede sacar captura ni ver en "recientes"
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        mostrar()
    }

    override fun onStop() { super.onStop(); salioA = System.currentTimeMillis(); refresco?.let { manejador.removeCallbacks(it) } }
    override fun onRestart() { super.onRestart(); if (System.currentTimeMillis() - salioA > 30_000) desbloqueado = false; mostrar() }

    private fun mostrar() {
        when {
            Cripto.leer(this, "app_hash") == null -> pasoContrasena()
            Cripto.leer(this, "cuenta_refresh") == null -> if (desbloqueado) pasoCuenta() else bloqueo()
            !desbloqueado -> bloqueo()
            else -> monitor()
        }
    }

    // ================= Piezas de pantalla =================
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun fondoRedondo(color: Int, borde: Int? = null, r: Int = 16) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat(); borde?.let { setStroke(dp(1), it) } }
    private fun texto(t: String, tam: Float = 15f, color: Int = TEXTO, negrita: Boolean = false) = TextView(this).apply {
        text = t; textSize = tam; setTextColor(color); if (negrita) typeface = Typeface.DEFAULT_BOLD; setLineSpacing(0f, 1.15f)
    }
    private fun boton(t: String, color: Int = ACENTO, texto: Int = Color.WHITE, al: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 16f; setTextColor(texto); background = fondoRedondo(color, r = 14)
        setPadding(dp(16), dp(14), dp(16), dp(14)); setOnClickListener { al() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
    }
    private fun tarjeta(vararg vs: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = fondoRedondo(PANEL, BORDE); setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        vs.forEach { addView(it) }
    }
    private fun pantalla(construir: LinearLayout.() -> Unit) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(28), dp(18), dp(28)); construir() }
        setContentView(ScrollView(this).apply { setBackgroundColor(FONDO); addView(col) })
    }
    private fun encabezado(col: LinearLayout, sub: String) {
        col.addView(texto("Iara Servidor", 26f, TEXTO, true))
        col.addView(texto(sub, 14f, SUAVE))
    }
    private fun campo(pista: String, clave: Boolean = false) = EditText(this).apply {
        hint = pista; setHintTextColor(SUAVE); setTextColor(TEXTO); textSize = 16f; background = fondoRedondo(FONDO, BORDE, 12)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        inputType = if (clave) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
    }

    // ================= Configuración (solo la primera vez) =================
    private fun pasoContrasena() {
        val clave = Cripto.generarContrasena()
        pantalla {
            encabezado(this, "Paso 1 de 3 · Tu contraseña")
            addView(tarjeta(
                texto("Esta es la contraseña de respaldo, por si la huella no funciona. Se genera acá, en el celu: nadie más la conoce.", 15f, SUAVE),
                texto(clave, 34f, CIAN, true).apply { gravity = Gravity.CENTER; setPadding(0, dp(18), 0, dp(18)); setTextIsSelectable(true); typeface = Typeface.MONOSPACE },
                texto("Guardala ahora en tus contraseñas (por ejemplo, en el administrador de contraseñas de Google). No se vuelve a mostrar.", 14f, SUAVE)
            ))
            addView(boton("📋 Copiarla", PANEL, TEXTO) {
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("contraseña", clave))
                Toast.makeText(this@MainActivity, "Copiada. Pegala en tus contraseñas y después borrá el portapapeles.", Toast.LENGTH_LONG).show()
            })
            addView(boton("Ya la guardé ✅") {
                AlertDialog.Builder(this@MainActivity).setTitle("¿Seguro que la guardaste?")
                    .setMessage("Si te olvidás la contraseña y la huella no anda, vas a tener que borrar los datos de la app y configurarla de nuevo.")
                    .setPositiveButton("Sí, la guardé") { _, _ -> Cripto.ponerContrasena(this@MainActivity, clave); desbloqueado = true; pasoCuenta() }
                    .setNegativeButton("Volver", null).show()
            })
        }
    }

    private fun pasoCuenta() {
        pantalla {
            encabezado(this, "Paso 2 de 3 · La cuenta servidor")
            addView(tarjeta(texto("Escribí el mail y la contraseña de la cuenta \"servidor\" que creaste en Iara. Con esta cuenta el celu solo puede tocar su parte de Firebase.", 15f, SUAVE)))
            val mail = campo("Mail de la cuenta servidor").apply { setText(Cripto.leer(this@MainActivity, "cuenta_email") ?: "santidratler+servidor@gmail.com") }
            val clave = campo("Contraseña", true)
            val estado = texto("", 14f, SUAVE)
            addView(mail); addView(clave); addView(estado)
            addView(boton("Conectar") {
                estado.text = "Probando…"; estado.setTextColor(SUAVE)
                val m = mail.text.toString().trim(); val c = clave.text.toString()
                thread {
                    val error = try { Nube(this@MainActivity).iniciarSesion(m, c) } catch (e: Exception) { "Sin conexión: ${e.message}" }
                    runOnUiThread {
                        if (error == null) pasoPermisos() else { estado.text = "❌ $error"; estado.setTextColor(ROJO) }
                    }
                }
            })
        }
    }

    @SuppressLint("BatteryLife")
    private fun pasoPermisos() {
        pantalla {
            encabezado(this, "Paso 3 de 3 · Que Android no lo apague")
            addView(tarjeta(texto("Para que el servidor ande siempre, Android no tiene que cerrarlo para ahorrar batería. Tocá el botón y elegí \"Permitir\".\n\nTambién te conviene activar en Ajustes → Batería → \"Proteger batería\" (carga hasta 80 %), porque el celu va a estar siempre enchufado.", 15f, SUAVE)))
            addView(boton("🔋 No optimizar la batería") {
                val pm = getSystemService(POWER_SERVICE) as PowerManager
                if (!pm.isIgnoringBatteryOptimizations(packageName))
                    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                else Toast.makeText(this@MainActivity, "Ya está listo ✅", Toast.LENGTH_SHORT).show()
            })
            addView(boton("Encender el servidor ▶️", VERDE) { ServicioIara.iniciar(this@MainActivity); desbloqueado = true; monitor() })
        }
    }

    // ================= Bloqueo =================
    private fun bloqueo() {
        pantalla {
            encabezado(this, "Bloqueado 🔒")
            val clave = campo("Contraseña de 10 caracteres", true)
            val error = texto("", 14f, ROJO)
            addView(tarjeta(texto("Usá tu huella o la contraseña para entrar.", 15f, SUAVE), clave, error))
            addView(boton("Entrar") {
                if (Cripto.contrasenaCorrecta(this@MainActivity, clave.text.toString())) { desbloqueado = true; mostrar() }
                else { error.text = "Contraseña incorrecta"; clave.setText("") }
            })
            val bm = BiometricManager.from(this@MainActivity)
            if (bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS) {
                addView(boton("👆 Usar huella", PANEL, TEXTO) { pedirHuella() })
                manejador.postDelayed({ pedirHuella() }, 300)
            }
        }
    }

    private fun pedirHuella() {
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) { desbloqueado = true; mostrar() }
        })
        prompt.authenticate(BiometricPrompt.PromptInfo.Builder()
            .setTitle("Iara Servidor").setSubtitle("Poné tu huella para entrar")
            .setNegativeButtonText("Usar contraseña")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK)
            .build())
    }

    // ================= Monitor =================
    private fun monitor() {
        if (ServicioIara.instancia == null && Cripto.leer(this, "cuenta_refresh") != null) ServicioIara.iniciar(this)
        val estado = texto("", 22f, TEXTO, true)
        val detalle = texto("", 14f, SUAVE)
        val equipo = texto("", 14f, TEXTO)
        val agentes = texto("", 14f, TEXTO)
        val barras = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val registro = texto("", 12f, SUAVE).apply { typeface = Typeface.MONOSPACE }
        val actualizar = boton("⬆️ Actualizar servidor", CIAN, FONDO) { instalarActualizacion() }.apply { visibility = View.GONE }
        val parar = boton("🛑 PARAR TODO", ROJO) {
            AlertDialog.Builder(this).setTitle("¿Parada total?")
                .setMessage("Se cortan al instante todos los agentes y el servidor queda parado hasta que toques \"Reanudar\".")
                .setPositiveButton("PARAR") { _, _ -> ServicioIara.iniciar(this, ServicioIara.ACCION_PARAR) }
                .setNegativeButton("Cancelar", null).show()
        }.apply { textSize = 20f; setPadding(dp(16), dp(20), dp(16), dp(20)) }
        val reanudar = boton("▶️ Reanudar", VERDE) { ServicioIara.iniciar(this, ServicioIara.ACCION_REANUDAR) }
        val reiniciar = boton("🔄 Reiniciar servidor", PANEL, TEXTO) { ServicioIara.iniciar(this, ServicioIara.ACCION_REINICIAR); Toast.makeText(this, "Reiniciando…", Toast.LENGTH_SHORT).show() }
        pantalla {
            encabezado(this, "Monitor")
            addView(tarjeta(estado, detalle))
            addView(actualizar); addView(parar); addView(reanudar); addView(reiniciar)
            addView(tarjeta(texto("📱 El celu", 16f, TEXTO, true), equipo))
            addView(tarjeta(texto("🤖 Agentes", 16f, TEXTO, true), agentes))
            addView(tarjeta(texto("💾 Almacenamiento (50 GB, cifrado AES-256)", 16f, TEXTO, true), barras))
            addView(tarjeta(texto("📜 Registro", 16f, TEXTO, true), registro))
            addView(boton("🔒 Bloquear", PANEL, TEXTO) { desbloqueado = false; mostrar() })
        }
        val r = object : Runnable {
            override fun run() {
                estado.text = Estado.textoModo()
                estado.setTextColor(when (Estado.modo) { "activo" -> VERDE; "parado" -> ROJO; else -> Color.parseColor("#F59E0B") })
                val hace = if (Estado.ultimoLatido == 0L) "todavía no" else "hace ${(System.currentTimeMillis() - Estado.ultimoLatido) / 1000} s"
                detalle.text = "Último aviso a Firebase: $hace" + (if (Estado.errorLatido.isNotEmpty()) "\n⚠️ ${Estado.errorLatido}" else "") +
                    "\nEncendido hace ${duracion(System.currentTimeMillis() - Estado.inicio)} · versión ${BuildConfigVersion.nombre(this@MainActivity)}"
                equipo.text = "🔋 Batería: ${Estado.bateria}% ${if (Estado.cargando) "(enchufado ⚡)" else "(desenchufado)"}\n🌡️ Temperatura: ${Estado.temperatura} °C\n" +
                    "📶 ${if (Estado.wifi) "Wi-Fi" else "Sin Wi-Fi"} · ${if (Estado.internet) "con internet" else "sin internet"}\n🧠 RAM libre: ${Estado.ramLibreMb} de ${Estado.ramTotalMb} MB"
                val nombreTipo = mapOf("mision" to "una misión", "horario" to "un agente con horario", "condicion" to "un vigilante").getOrDefault(Estado.agenteTipo, "un agente")
                agentes.text = (if (Estado.agentesCorriendo > 0) "▶️ Corriendo $nombreTipo hace ${duracion(System.currentTimeMillis() - Estado.agenteDesde)}" else "💤 Ninguno corriendo ahora") +
                    "\n⏳ Esperando: ${Estado.agentesEsperando}\nVan de a uno, con un máximo de 2 horas cada uno. (Por privacidad no se muestra qué pidió cada usuario.)"
                parar.visibility = if (Estado.modo == "parado") View.GONE else View.VISIBLE
                reanudar.visibility = if (Estado.modo == "parado") View.VISIBLE else View.GONE
                actualizar.visibility = if (Estado.hayActualizacion != null) View.VISIBLE else View.GONE
                actualizar.text = "⬆️ Actualizar a la versión ${Estado.hayActualizacion ?: ""}"
                dibujarBarras(barras)
                registro.text = Registro.ultimas(80).joinToString("\n").ifEmpty { "(vacío)" }
                manejador.postDelayed(this, 2000)
            }
        }
        refresco = r; manejador.post(r)
    }

    private fun dibujarBarras(cont: LinearLayout) {
        val b = ServicioIara.instancia?.boveda ?: Boveda(this)
        cont.removeAllViews()
        for ((parte, gb) in Config.CUOTAS_GB) {
            val usado = b.usado(parte); val lim = gb * Config.GB
            cont.addView(texto("${parte.replaceFirstChar { it.uppercase() }}: ${tam(usado)} de $gb GB", 13f, SUAVE).apply { setPadding(0, dp(6), 0, dp(2)) })
            cont.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; progress = ((usado * 1000) / lim).toInt().coerceIn(0, 1000) })
        }
        cont.addView(texto("\nTotal: ${tam(b.usadoTotal())} de 50 GB · Libre en el celu: ${tam(b.libreCelu())} (siempre se dejan ${Config.LIBRE_ANDROID_GB} GB para Android)", 13f, TEXTO))
    }

    private fun tam(b: Long) = when { b >= Config.GB -> "%.1f GB".format(b / Config.GB.toDouble()); b >= 1048576 -> "%.1f MB".format(b / 1048576.0); else -> "${b / 1024} KB" }
    private fun duracion(ms: Long): String { val m = ms / 60000; return if (m < 60) "$m min" else if (m < 1440) "${m / 60} h ${m % 60} min" else "${m / 1440} días" }

    // ================= Actualización =================
    private fun instalarActualizacion() {
        val url = Estado.urlActualizacion ?: return
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "Permití que Iara Servidor instale actualizaciones y volvé a tocar el botón", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))); return
        }
        Toast.makeText(this, "Bajando la versión nueva…", Toast.LENGTH_SHORT).show()
        thread {
            try {
                val dir = File(cacheDir, "actualizacion").apply { mkdirs() }; val apk = File(dir, "iara-servidor.apk")
                var c = URL(url).openConnection() as HttpURLConnection; c.instanceFollowRedirects = true
                var saltos = 0
                while (c.responseCode in 300..399 && saltos++ < 5) { val l = c.getHeaderField("Location"); c.disconnect(); c = URL(l).openConnection() as HttpURLConnection }
                c.inputStream.use { i -> apk.outputStream().use { o -> i.copyTo(o) } }
                Registro.anotar("⬆️ Bajé la actualización (${tam(apk.length())}), abriendo el instalador")
                val uri = FileProvider.getUriForFile(this, "ar.iara.servidor.archivos", apk)
                runOnUiThread { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)) }
            } catch (e: Exception) { runOnUiThread { Toast.makeText(this, "No pude bajar la actualización: ${e.message}", Toast.LENGTH_LONG).show() } }
        }
    }
}
