package ar.iara.servidor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.coroutines.coroutineContext

/**
 * Los agentes de Iara: corren de a UNO por vez, con un máximo de 2 horas cada uno.
 * Tipos: "mision" (una sola vez), "horario" (se repite) y "condicion" (vigila algo y avisa).
 */
class Agentes(private val nube: Nube, private val boveda: Boveda) {
    companion object {
        const val NUNCA = 9_000_000_000_000_000L
        const val MAX_MS = 2 * 3600_000L                 // límite de 2 horas por agente
        const val VIGILAR_CADA_MS = 30 * 60_000L         // las condiciones se revisan cada 30 min
        val ZONA: ZoneId = ZoneId.of("America/Argentina/Buenos_Aires")
        private val PENDIENTES = setOf("esperando", "programado", "vigilando")
    }

    data class Res(val texto: String, val imagenes: List<Herramientas.Imagen> = emptyList(), val archivo: Map<String, Any?>? = null, val avisar: Boolean = true, val presentacion: Map<String, Any?>? = null)

    private var ultimoAvance = 0L

    /** Se fija si hay algo para hacer y lo hace (uno solo). Lo llama el servicio cada 15 segundos. */
    suspend fun revisar(alcance: kotlinx.coroutines.CoroutineScope, trabajos: Job) {
        if (Estado.modo != "activo") return
        val vencidos = try { nube.consultar("agentes", "proximo", "LESS_THAN_OR_EQUAL", System.currentTimeMillis(), 8) } catch (e: Exception) {
            if (Estado.errorLatido.isEmpty()) Registro.anotar("⚠️ No pude revisar los agentes: ${e.message}"); return }
        val fila = vencidos.filter { (it.second["estado"] as? String) in PENDIENTES }
        Estado.agentesEsperando = maxOf(0, fila.size - 1)
        val (id, a) = fila.firstOrNull() ?: return
        // Corre como "hijo" de trabajos: así la parada total lo corta al instante
        alcance.launch(trabajos) { correr(id, a) }.join()
    }

    private suspend fun correr(id: String, a: Map<String, Any?>) {
        val ruta = "agentes/$id"
        val tipo = a["tipo"] as? String ?: "mision"
        val tarea = (a["tarea"] as? String ?: "").take(500)
        val inicio = System.currentTimeMillis()
        Estado.agentesCorriendo = 1; Estado.agenteTipo = tipo; Estado.agenteDesde = inicio; Estado.agentePasos = 0
        Registro.anotar("🤖 Arranca un agente ($tipo, ${id.take(6)})")
        try {
            nube.escribir(ruta, mapOf("estado" to "corriendo", "avance" to "Arrancando…", "empezo" to inicio))
            val lim = Herramientas.Limites()
            val h = Herramientas(lim)
            val res = withTimeout(MAX_MS) {
                val pasos = (a["plan"] as? List<*>)?.mapNotNull { it as? Map<*, *> }
                when {
                    tipo == "condicion" -> condicion(h, a)
                    !pasos.isNullOrEmpty() -> Plan(h) { avance(ruta, it) }.ejecutar(pasos)   // agente con pasos armados por Iara
                    else -> mision(h, tarea, a, ruta)
                }
            }
            Estado.agentePasos = lim.pasos
            val ahora = System.currentTimeMillis()
            val sig = when (tipo) { "horario" -> proximaVez(a["horario"] as? Map<*, *>); "condicion" -> ahora + VIGILAR_CADA_MS; else -> NUNCA }
            val datos = mutableMapOf<String, Any?>(
                "estado" to when (tipo) { "horario" -> "programado"; "condicion" -> "vigilando"; else -> "listo" },
                "proximo" to sig, "avance" to "", "error" to "", "ejecuciones" to ((a["ejecuciones"] as? Long ?: 0L) + 1), "ultimaVez" to ahora)
            if (tipo == "condicion") {
                val yaAviso = a["condicionCumplida"] == true
                datos["condicionCumplida"] = res.avisar
                datos["estadoCondicion"] = res.texto
                if (res.avisar && !yaAviso) datos.putAll(resultado(res, ahora))   // solo avisa cuando PASA a cumplirse
            } else datos.putAll(resultado(res, ahora))
            nube.escribir(ruta, datos)
            try { boveda.guardar("agentes", "$id-$ahora", JSONObject(mapOf("tipo" to tipo, "texto" to res.texto, "imagenes" to res.imagenes.size)).toString().toByteArray()) } catch (e: Exception) {}
            Registro.anotar("✅ Agente terminado (${(ahora - inicio) / 1000} s, ${lim.pasos} pasos)")
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                val parada = Estado.paradoManual
                Registro.anotar(if (parada) "🛑 Agente cortado por la parada total" else if (e is kotlinx.coroutines.TimeoutCancellationException) "⏱️ Agente cortado: pasó las 2 horas" else "⏸️ Agente en pausa (protector de batería)")
                try {
                    nube.escribir(ruta, when {
                        e is kotlinx.coroutines.TimeoutCancellationException -> mapOf("estado" to "error", "error" to "Se cortó porque tardó más de 2 horas", "proximo" to (if (tipo == "mision") NUNCA else proximaVez(a["horario"] as? Map<*, *>)), "avance" to "")
                        parada -> mapOf("estado" to "cancelado", "error" to "Lo cortó la parada total del servidor", "proximo" to NUNCA, "avance" to "")
                        else -> mapOf("estado" to "esperando", "proximo" to System.currentTimeMillis() + 10 * 60_000L, "avance" to "En pausa: el celu se está cuidando la batería. Sigue en un rato.")
                    })
                } catch (x: Exception) {}
            }
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
        } catch (e: Exception) {
            Registro.anotar("❌ Agente con error: ${e.message}")
            try {
                val reintento = tipo != "mision"
                nube.escribir(ruta, mapOf("estado" to if (reintento) (if (tipo == "horario") "programado" else "vigilando") else "error", "error" to (e.message ?: "error").take(300), "avance" to "",
                    "proximo" to if (tipo == "horario") proximaVez(a["horario"] as? Map<*, *>) else if (tipo == "condicion") System.currentTimeMillis() + VIGILAR_CADA_MS else NUNCA))
            } catch (x: Exception) {}
        } finally {
            Estado.agentesCorriendo = 0; Estado.agenteTipo = ""
        }
    }

    private fun resultado(r: Res, ahora: Long): Map<String, Any?> = mapOf(
        "resultado" to mapOf(
            "texto" to r.texto.take(9000),
            "imagenes" to r.imagenes.take(30).map { mapOf("url" to it.url, "miniatura" to it.miniatura, "titulo" to it.titulo.take(120), "autor" to it.autor.take(80), "licencia" to it.licencia.take(40), "pagina" to it.pagina) },
            "archivo" to r.archivo,
            "presentacion" to r.presentacion,
            "fecha" to ahora),
        "resultadoFecha" to ahora, "visto" to false)

    private suspend fun avance(ruta: String, texto: String) {
        coroutineContext.ensureActive()
        if (System.currentTimeMillis() - ultimoAvance < 2500) return
        ultimoAvance = System.currentTimeMillis()
        try { nube.escribir(ruta, mapOf("avance" to texto)) } catch (e: Exception) {}
    }

    // ================= Cuándo toca de nuevo =================
    fun proximaVez(h: Map<*, *>?): Long {
        val ahora = ZonedDateTime.now(ZONA)
        val cada = h?.get("cada") as? String ?: "dia"
        if (cada == "horas") return System.currentTimeMillis() + maxOf(1L, (h?.get("horas") as? Long) ?: 1L) * 3600_000L
        val hora = try { LocalTime.parse((h?.get("hora") as? String ?: "08:00").padStart(5, '0')) } catch (e: Exception) { LocalTime.of(8, 0) }
        var t = ahora.with(hora).withSecond(0).withNano(0)
        if (cada == "mes") {   // el día N de cada mes (1 a 28)
            val dia = ((h?.get("dia") as? Long) ?: 1L).toInt().coerceIn(1, 28)
            var m = ahora.withDayOfMonth(dia).with(hora).withSecond(0).withNano(0)
            if (!m.isAfter(ahora)) m = m.plusMonths(1).withDayOfMonth(dia)
            return m.toInstant().toEpochMilli()
        }
        if (cada == "semana") {
            val dia = ((h?.get("dia") as? Long) ?: 1L).toInt()   // 0 = domingo
            val objetivo = DayOfWeek.of(if (dia == 0) 7 else dia)
            while (t.dayOfWeek != objetivo || !t.isAfter(ahora)) t = t.plusDays(1)
        } else if (!t.isAfter(ahora)) t = t.plusDays(1)
        return t.toInstant().toEpochMilli()
    }

    // ================= Filtros que se pueden pedir =================
    class Filtros(t: String) {
        private val n = Herramientas.norm(t)
        val cantidad: Int = Regex("(?:\\b(?:maximo|como maximo|hasta|solo|unas?|unos?)\\s+)?(\\d{1,3})\\s*(?:imagenes|fotos|resultados|ideas|opciones|cosas|noticias|como maximo)").find(n)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 30) ?: 12
        val orientacion: String? = when { Regex("horizontal|apaisad").containsMatchIn(n) -> "horizontal"; Regex("vertical|para el celu|de celular").containsMatchIn(n) -> "vertical"; else -> null }
        val excluir: List<String> = Regex("(?:\\bsin |que no (?:tenga|tengan|diga|digan|mencione|hable de) )([a-z0-9ñ ]{3,30}?)(?=$|,|\\.| y | solo| que| en )").findAll(n).map { it.groupValues[1].trim() }.filter { it.isNotBlank() }.toList()
        val sitio: String? = Regex("solo (?:de|del sitio|en) ([a-z0-9.-]+\\.[a-z]{2,})").find(n)?.groupValues?.get(1)
        val desde: Int? = Regex("(?:desde|a partir de|despues de)(?: el| del)?(?: ano)? (1[5-9]\\d\\d|20\\d\\d)").find(n)?.groupValues?.get(1)?.toInt()
        val hasta: Int? = Regex("(?:hasta|antes de)(?: el| del)?(?: ano)? (1[5-9]\\d\\d|20\\d\\d)").find(n)?.groupValues?.get(1)?.toInt()
        val excel = Regex("excel|xlsx|planilla|hoja de calculo").containsMatchIn(n)
        val gratis = Regex("\\bgratis|gratuit").containsMatchIn(n)
    }

    /** Lo que hay que buscar, sin las palabras de la orden ni los filtros. */
    private fun temaDe(t: String): String {
        var s = Herramientas.norm(t).replace(Regex(",?\\s*(y )?(que )?(se )?(actualice|actualicen|renueve)[^.]*$"), " ")
        s = s.replace(Regex("\\.?\\btxt\\b|\\b(en|como) (un )?(excel|xlsx|planilla|archivo)\\b"), " ")
        s = s.replace(Regex("\\b(buscame|busca|buscar|investiga|investigame|averigua|averiguame|arma|armame|hace|haceme|crea|creame|genera|pasame|decime|quiero|necesito|por favor|porfa|podes|podrias)\\b"), " ")
        s = s.replace(Regex("\\b(resumen|lista|listado|archivo|informe|excel|planilla|imagenes|imagen|fotos|foto|fondos de pantalla|solo|solamente|cosas|gratis|gratuitas?|gratuitos?)\\b"), " ")
        s = s.replace(Regex("\\b(todos los|todas las|los|las|el|la)\\b"), " ")
        s = s.replace(Regex("(?:desde|a partir de|despues de|hasta|antes de)(?: el| del)?(?: ano)? (1[5-9]\\d\\d|20\\d\\d)"), " ")
        s = s.replace(Regex("\\b(sin|que no (tenga|tengan|diga|digan|mencione|hable de)) [a-z0-9ñ ]{3,30}?(?=$|,|\\.| y )"), " ")
        s = s.replace(Regex("\\b(de|del|sitio|en) [a-z0-9.-]+\\.(com|ar|org|net|edu)[a-z.]*"), " ")
        s = s.replace(Regex("\\b(\\d{1,3})\\s*(imagenes|fotos|resultados|como maximo)\\b|\\b(horizontales|horizontal|verticales|vertical|como maximo|maximo)\\b"), " ")
        s = s.replace(Regex("[^a-z0-9ñ ]"), " ").replace(Regex("\\s+"), " ").trim()
        var antes: String
        do { antes = s
            s = s.replace(Regex("^(un|una|unos|unas|con|de|del|sobre|acerca de|que|y|para)\\s+"), "").replace(Regex("\\s+(y|que|para|sobre|de|del|con|un|una)$"), "").trim()
        } while (s != antes)
        return s.ifBlank { Herramientas.norm(t).take(80) }
    }

    // ================= Misión (una vez) y horario =================
    private suspend fun mision(h: Herramientas, tarea: String, a: Map<String, Any?>, ruta: String): Res {
        val n = Herramientas.norm(tarea); val f = Filtros(tarea)
        return when {
            Regex("\\b(imagen|imagenes|fotos?|fondos? de pantalla|wallpaper)").containsMatchIn(n) -> imagenes(h, tarea, f, ruta)
            Regex("\\b(txt|excel|xlsx|planilla|archivo|listado|lista de|todos los|todas las)\\b").containsMatchIn(n) -> lista(h, tarea, f, ruta)
            Regex("\\b(clima|tiempo|temperatura|pronostico|viento|dolar|cotizacion|noticias|titulares)\\b").containsMatchIn(n) -> datosDeHoy(h, tarea, a, f, ruta)
            else -> investigar(h, tarea, f, ruta)
        }
    }

    private suspend fun imagenes(h: Herramientas, tarea: String, f: Filtros, ruta: String): Res {
        val tema = temaDe(tarea)
        avance(ruta, "Buscando imágenes de «$tema»…")
        var imgs = h.imagenes(tema, f.cantidad, f.orientacion)
        if (f.excluir.isNotEmpty()) imgs = imgs.filter { i -> f.excluir.none { Herramientas.norm(i.titulo).contains(it) } }
        if (imgs.isEmpty()) return Res("No encontré imágenes libres de «$tema» 😕 Probá con otras palabras (a veces en inglés hay más).")
        return Res("Te encontré ${imgs.size} imágenes de «$tema»${f.orientacion?.let { " ($it" + "es)" } ?: ""} 📸\nTodas tienen licencia libre: abajo de cada una dice de quién es.", imgs)
    }

    private suspend fun lista(h: Herramientas, tarea: String, f: Filtros, ruta: String): Res {
        val tema = temaDe(tarea)
        avance(ruta, "Buscando una lista de «$tema» en Wikipedia…")
        val (titulo, filas0) = h.tablaWikipedia(tema)?.takeIf { (t, _) -> Herramientas.norm(t).split(" ").any { w -> w.length > 4 && Herramientas.norm(tema).contains(w.take(5)) } }
            ?: return investigar(h, tarea, f, ruta, conArchivo = true)
        avance(ruta, "Armando la lista con ${filas0.size} filas…")
        val anio = Regex("\\b(1[5-9]\\d\\d|20\\d\\d)\\b")
        val cab = filas0.first().takeIf { r -> r.none { anio.containsMatchIn(it) } && r.size > 1 }
        var filas = (if (cab != null) filas0.drop(1) else filas0).filter { it.any { c -> c.isNotBlank() } }
        if (f.desde != null || f.hasta != null) filas = filas.filter { r ->
            val y = r.firstNotNullOfOrNull { anio.find(it)?.value?.toInt() } ?: return@filter false
            (f.desde == null || y >= f.desde) && (f.hasta == null || y <= f.hasta) }
        if (f.excluir.isNotEmpty()) filas = filas.filter { r -> f.excluir.none { e -> r.any { Herramientas.norm(it).contains(e) } } }
        filas = filas.distinctBy { it.joinToString("|") }.take(2000)
        if (filas.isEmpty()) return Res("Encontré «$titulo» en Wikipedia, pero con esas condiciones no quedó nada 😕")
        val cols = minOf(4, filas.maxOf { it.size })
        val nombre = tema.split(" ").take(5).joinToString("-").ifBlank { "lista" }
        val condic = listOfNotNull(f.desde?.let { "desde $it" }, f.hasta?.let { "hasta $it" }).joinToString(" y ")
        return if (f.excel) {
            val todas = (listOfNotNull(cab?.take(cols)) + filas.map { it.take(cols) }).map { r -> r.joinToString("\t") }
            Res("Listo, te armé el Excel con ${filas.size} filas de «$titulo»${if (condic.isNotEmpty()) " ($condic)" else ""} 📊\nFuente: Wikipedia.", archivo = mapOf("nombre" to "$nombre.xlsx", "tipo" to "xlsx", "filas" to todas))
        } else {
            val txt = buildString {
                append(titulo).append(if (condic.isNotEmpty()) " ($condic)" else "").append("\n").append("=".repeat(minOf(60, titulo.length))).append("\n\n")
                filas.forEach { r -> append("• ").append(r.take(cols).filter { it.isNotBlank() }.joinToString(" — ")).append("\n") }
                append("\nFuente: https://es.wikipedia.org/wiki/").append(titulo.replace(' ', '_')).append("\n")
            }
            Res("Listo, te armé el .txt con ${filas.size} renglones de «$titulo»${if (condic.isNotEmpty()) " ($condic)" else ""} 📄", archivo = mapOf("nombre" to "$nombre.txt", "tipo" to "txt", "contenido" to txt.take(200_000)))
        }
    }

    private suspend fun investigar(h: Herramientas, tarea: String, f: Filtros, ruta: String, conArchivo: Boolean = false): Res {
        val tema = temaDe(tarea) + if (f.gratis) " gratis" else ""
        avance(ruta, "Buscando «$tema» en varios buscadores…")
        var res = h.buscar(tema, 12)
        f.sitio?.let { s -> res = res.filter { it.url.contains(s) } }
        if (f.excluir.isNotEmpty()) res = res.filter { r -> f.excluir.none { Herramientas.norm(r.titulo + " " + r.resumen).contains(it) } }
        if (res.isEmpty()) return Res("No encontré nada sobre «$tema» con esas condiciones 😕")
        val claves = Herramientas.norm(tema).split(" ").filter { it.length >= 4 }.toSet()
        val oraciones = mutableListOf<Triple<Int, String, String>>()   // puntaje, oración, fuente
        val leidas = mutableListOf<Herramientas.Resultado>()
        for (r in (res.filter { it.fuente == "Wikipedia" }.take(1) + res.filter { it.fuente != "Wikipedia" }).take(5)) {
            avance(ruta, "Leyendo ${leidas.size + 1} de 5: ${r.titulo.take(50)}")
            val texto = try { h.leerPagina(r.url) } catch (e: Exception) { continue }
            leidas += r
            texto.split(Regex("(?<=[.!?])\\s+|\\n")).map { it.trim() }.filter { it.length in 40..420 && !it.contains("cookie", true) && !it.contains("suscrib", true) }
                .forEach { o -> val no = Herramientas.norm(o)
                    if (f.excluir.any { no.contains(it) }) return@forEach
                    val p = claves.count { no.contains(it) }
                    if (p > 0) oraciones += Triple(p, o, r.titulo) }
        }
        val elegidas = oraciones.sortedByDescending { it.first }.distinctBy { Herramientas.norm(it.second).take(50) }.take(8)
        val cuerpo = if (elegidas.isNotEmpty()) elegidas.joinToString("\n") { "• " + it.second } else res.take(6).joinToString("\n") { "• ${it.titulo}: ${it.resumen.take(200)}" }
        val fuentes = (leidas.ifEmpty { res.take(5) }).take(5).joinToString("\n") { "• ${it.titulo.take(70)} — ${it.url}" }
        if (conArchivo) {   // "hacé un excel/txt con ..." sin tabla en Wikipedia: los datos encontrados van al archivo
            val urlDe = (leidas + res).associate { it.titulo to it.url }
            val datos = oraciones.filter { o -> Regex("\\d").containsMatchIn(o.second) || o.first >= 2 }.sortedByDescending { it.first + if (Regex("\\d").containsMatchIn(it.second)) 2 else 0 }
                .distinctBy { Herramientas.norm(it.second).take(50) }.take(40)
            if (datos.isNotEmpty()) {
                val nombre = temaDe(tarea).split(" ").take(6).joinToString("-").ifBlank { "datos" }
                val hoy = java.time.LocalDate.now(ZONA).toString()
                return if (f.excel) Res("Listo, te armé el Excel con ${datos.size} datos sobre «${temaDe(tarea)}» (actualizado el $hoy) 📊\nSon datos juntados de internet: si es para algo importante, chequealos con la fuente oficial.",
                    archivo = mapOf("nombre" to "$nombre.xlsx", "tipo" to "xlsx", "filas" to listOf("Dato\tFuente\tLink") + datos.map { "${it.second.replace('\t', ' ')}\t${it.third}\t${urlDe[it.third] ?: ""}" }))
                else Res("Listo, te armé el .txt con ${datos.size} datos sobre «${temaDe(tarea)}» (actualizado el $hoy) 📄",
                    archivo = mapOf("nombre" to "$nombre.txt", "tipo" to "txt", "contenido" to (temaDe(tarea) + "\n\n" + datos.joinToString("\n") { "• ${it.second} (${it.third})" } + "\n\nFuentes:\n$fuentes\nActualizado por Iara el $hoy\n")))
            }
        }
        return Res("🔎 Investigué sobre «${temaDe(tarea)}»:\n\n$cuerpo\n\nFuentes:\n$fuentes")
    }

    private suspend fun datosDeHoy(h: Herramientas, tarea: String, a: Map<String, Any?>, f: Filtros, ruta: String): Res {
        val n = Herramientas.norm(tarea); val partes = mutableListOf<String>()
        val lugar = (a["lugar"] as? String)?.takeIf { it.isNotBlank() }
            ?: Regex("(?:en|de|para) ([A-ZÁÉÍÓÚÑ][\\wáéíóúñ]+(?: [A-ZÁÉÍÓÚÑ][\\wáéíóúñ]+)*)").find(tarea)?.groupValues?.get(1) ?: "Buenos Aires"
        if (Regex("\\b(clima|tiempo|temperatura|pronostico|viento|lluvia)\\b").containsMatchIn(n)) {
            avance(ruta, "Mirando el clima en $lugar…")
            val c = h.clima(lugar)
            partes += "🌤️ Clima en ${c.lugar}: ${c.temp.toInt()} °C (sensación ${c.sensacion.toInt()} °C), ${c.descripcion}. Hoy entre ${c.minima.toInt()} y ${c.maxima.toInt()} °C, ${c.lluvia}% de lluvia. Viento ${c.viento.toInt()} nudos (ráfagas de ${c.rafagas.toInt()})."
        }
        if (Regex("\\b(dolar|cotizacion|blue)\\b").containsMatchIn(n)) {
            avance(ruta, "Mirando el dólar…")
            partes += "💵 Dólar hoy:\n" + h.dolar().filter { it.third != null }.joinToString("\n") { "• ${it.first}: compra ${it.second?.let { v -> "$" + v.toInt() } ?: "—"} · venta $" + it.third!!.toInt() }
        }
        if (Regex("\\b(noticias|titulares)\\b").containsMatchIn(n)) {
            val tema = temaDe(tarea).replace(Regex("\\b(noticias|titulares|de hoy|hoy|del dia|ultimas)\\b"), " ").replace(Regex("^\\s*(sobre|de|del|acerca de)\\s+"), "").replace(Regex("\\s+"), " ").trim()
            avance(ruta, "Leyendo los titulares${if (tema.isNotBlank()) " de «$tema»" else ""}…")
            partes += "📰 Noticias${if (tema.isNotBlank()) " de $tema" else ""}:\n" + h.noticias(tema.ifBlank { null }, f.cantidad.coerceAtMost(10)).joinToString("\n") { "• ${it.titulo} (${it.fuente})" }
        }
        if (partes.isEmpty()) return investigar(h, tarea, f, ruta)
        return Res(partes.joinToString("\n\n"))
    }

    // ================= Condición (vigila y avisa) =================
    private fun condicion(h: Herramientas, a: Map<String, Any?>): Res {
        val c = a["condicion"] as? Map<*, *> ?: throw IllegalStateException("Falta la condición")
        val clase = c["clase"] as? String ?: "dolar"
        val signo = c["signo"] as? String ?: ">"
        val valor = (c["valor"] as? Number)?.toDouble() ?: 0.0
        fun cumple(x: Double) = if (signo == "<") x < valor else x > valor
        return when (clase) {
            "dolar" -> {
                val casa = Herramientas.norm(c["casa"] as? String ?: "blue")
                val d = h.dolar().firstOrNull { Herramientas.norm(it.first).contains(casa) } ?: throw IllegalStateException("No encontré el dólar $casa")
                val venta = d.third ?: throw IllegalStateException("Sin cotización ahora")
                val si = cumple(venta)
                Res(if (si) "🚨 ¡El dólar ${d.first} está a $${venta.toInt()}! (${if (signo == "<") "bajó de" else "pasó los"} $${valor.toInt()})" else "Dólar ${d.first}: $${venta.toInt()} (todavía no ${if (signo == "<") "bajó de" else "pasó"} $${valor.toInt()})", avisar = si)
            }
            "viento" -> {
                val k = h.clima(c["lugar"] as? String ?: "Ushuaia")
                val v = maxOf(k.vientoMaxHoy, k.viento)
                val si = cumple(v)
                Res(if (si) "🌬️ ¡Hay viento en ${k.lugar}! Hoy llega a ${v.toInt()} nudos (ráfagas de ${k.rafagas.toInt()}). ¡A navegar! 🏄" else "Viento en ${k.lugar}: hasta ${v.toInt()} nudos (pediste ${if (signo == "<") "menos de" else "más de"} ${valor.toInt()})", avisar = si)
            }
            "lluvia" -> {
                val k = h.clima(c["lugar"] as? String ?: "Ushuaia")
                val si = cumple(k.lluvia.toDouble())
                Res(if (si) "🌧️ Ojo: hoy en ${k.lugar} hay ${k.lluvia}% de probabilidad de lluvia." else "Lluvia en ${k.lugar}: ${k.lluvia}% (pediste avisar desde ${valor.toInt()}%)", avisar = si)
            }
            else -> throw IllegalStateException("No conozco esa condición")
        }
    }
}
