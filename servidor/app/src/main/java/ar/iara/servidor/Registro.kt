package ar.iara.servidor

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Registro de actividad: qué hizo el servidor y cuándo. Se guarda cifrado, un archivo por día, en la parte "registro". */
object Registro {
    private val lineas = ArrayDeque<String>()
    private var boveda: Boveda? = null
    private var diaActual = ""
    private val hoyBuf = StringBuilder()
    private val hora = SimpleDateFormat("HH:mm:ss", Locale("es", "AR"))
    private val dia = SimpleDateFormat("yyyy-MM-dd", Locale("es", "AR"))

    fun iniciar(b: Boveda) {
        boveda = b
        diaActual = dia.format(Date())
        b.leer("registro", diaActual)?.let { hoyBuf.append(String(it)); String(it).lines().filter { l -> l.isNotBlank() }.takeLast(200).forEach { l -> lineas.addLast(l) } }
    }

    @Synchronized
    fun anotar(texto: String) {
        val ahora = Date()
        val linea = "${hora.format(ahora)}  $texto"
        lineas.addLast(linea)
        while (lineas.size > 300) lineas.removeFirst()
        val d = dia.format(ahora)
        if (d != diaActual) { diaActual = d; hoyBuf.setLength(0) }
        hoyBuf.append(linea).append('\n')
        try { boveda?.guardar("registro", diaActual, hoyBuf.toString().toByteArray()) } catch (e: Exception) {}
    }

    @Synchronized
    fun ultimas(n: Int = 120): List<String> = lineas.toList().takeLast(n).reversed()
}
