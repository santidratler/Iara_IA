package ar.iara.servidor

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/**
 * Agentes con PASOS: Iara arma el plan (según lo que el usuario eligió con los botones) y el celu lo sigue en orden.
 * Pasos posibles (lista cerrada): noticias, buscar, leer, numeros, texto, imagenes, tabla, pptx, salida.
 */
class Plan(private val h: Herramientas, private val avance: suspend (String) -> Unit) {
    /** Lo que se va juntando entre un paso y el siguiente. */
    private val resultados = mutableListOf<Herramientas.Resultado>()
    private val textos = mutableListOf<Pair<String, Herramientas.Resultado>>()   // texto leído + de dónde salió
    private var filas: MutableList<List<String>>? = null
    private var encabezado: List<String>? = null
    private var tituloTabla = ""
    private val lineas = mutableListOf<String>()
    private var imagenes = listOf<Herramientas.Imagen>()
    private var presentacion: Map<String, Any?>? = null
    private var tema = ""

    private fun txt(p: Map<*, *>, k: String, def: String = "") = (p[k] as? String)?.takeIf { it.isNotBlank() } ?: def
    private fun num(p: Map<*, *>, k: String, def: Int) = ((p[k] as? Number)?.toInt() ?: def)
    @Suppress("UNCHECKED_CAST") private fun lista(p: Map<*, *>, k: String) = (p[k] as? List<*>)?.mapNotNull { it as? String }?.filter { it.isNotBlank() } ?: emptyList()

    private fun pasaFiltros(texto: String, url: String, fuentes: List<String>, evitar: List<String>): Boolean {
        val n = Herramientas.norm(texto + " " + url)
        if (evitar.any { n.contains(Herramientas.norm(it)) }) return false
        if (fuentes.isNotEmpty() && fuentes.none { n.contains(Herramientas.norm(it).removePrefix("www.")) }) return false
        return true
    }

    suspend fun ejecutar(pasos: List<Map<*, *>>): Agentes.Res {
        val total = pasos.size
        pasos.forEachIndexed { i, p ->
            val accion = txt(p, "accion")
            val etiqueta = txt(p, "etiqueta", accion)
            avance("Paso ${i + 1} de $total: $etiqueta…")
            if (txt(p, "tema").isNotBlank()) tema = txt(p, "tema")
            when (accion) {
                "noticias" -> {
                    val max = num(p, "max", 8)
                    val r = h.noticias(txt(p, "consulta", tema).ifBlank { null }, (max * 3).coerceAtMost(40))
                        .filter { pasaFiltros(it.titulo + " " + it.fuente, it.url, lista(p, "fuentes"), lista(p, "evitar")) }.take(max)
                    resultados += r
                    r.forEach { lineas += "• ${it.titulo} (${it.fuente})" + if (it.url.isNotBlank()) "\n  ${it.url}" else "" }
                }
                "buscar" -> {
                    val consulta = txt(p, "consulta", tema)
                    var r = h.buscar(consulta, 14).filter { pasaFiltros(it.titulo + " " + it.resumen, it.url, lista(p, "fuentes"), lista(p, "evitar")) }
                    if (txt(p, "idioma") == "es") r = r.filter { !it.url.contains("en.wikipedia") }
                    resultados += r.take(num(p, "max", 10))
                }
                "leer" -> {
                    val max = num(p, "max", 4)
                    for (r in resultados.filter { it.url.startsWith("http") && !it.url.contains("news.google.com") }.distinctBy { it.url }.take(max)) {
                        avance("Paso ${i + 1} de $total: leyendo ${r.titulo.take(40)}…")
                        try { textos += h.leerPagina(r.url) to r } catch (e: Exception) { Registro.anotar("   leer: ${e.message}") }
                    }
                    resultados.filter { it.resumen.isNotBlank() }.forEach { textos += it.resumen to it }   // los resúmenes también sirven
                }
                "numeros" -> numeros(p)
                "texto" -> texto(p)
                "imagenes" -> imagenes = h.imagenes(txt(p, "consulta", tema), num(p, "max", 12), txt(p, "orientacion").ifBlank { null })
                "tabla" -> h.tablaWikipedia(txt(p, "consulta", tema))?.let { (t, f) -> tituloTabla = t; encabezado = f.firstOrNull(); filas = f.drop(1).toMutableList() }
                "pptx" -> presentacion = Presentacion(h).armar(txt(p, "tema", tema), (p["diapositivas"] as? List<*>)?.mapNotNull { it as? Map<*, *> } ?: emptyList(), txt(p, "paleta", "auto")) { avance("Paso ${i + 1} de $total: $it") }
                "salida" -> return salida(p)
            }
        }
        return salida(emptyMap<String, Any?>())
    }

    // ---------- Números y montos (con fila por mes si se pidió un período) ----------
    private val MESES = listOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre")
    private val MONTO = Regex("(?:US\\$|u\\\$s|\\$)\\s?[\\d.,]+(?:\\s*(?:billones|mil millones|millones|millón|mil|bn|M))?|[\\d.,]+\\s*(?:billones|mil millones|millones) de (?:pesos|dólares)|[\\d.,]+\\s?%")

    private fun oracionesConDatos(): List<Triple<String, Herramientas.Resultado, Int>> {
        val claves = Herramientas.norm(tema).split(" ").filter { it.length >= 4 }.toSet()
        return textos.flatMap { (t, r) -> t.split(Regex("(?<=[.!?])\\s+|\\n")).map { it.trim() }.filter { it.length in 30..420 }.map { o ->
            val no = Herramientas.norm(o)
            Triple(o, r, claves.count { no.contains(it) } * 2 + (if (MONTO.containsMatchIn(o)) 3 else if (Regex("\\d").containsMatchIn(o)) 1 else 0)) } }
            .filter { it.third >= 3 }.sortedByDescending { it.third }.distinctBy { Herramientas.norm(it.first).take(50) }
    }

    private fun numeros(p: Map<*, *>) {
        val datos = oracionesConDatos().filter { Regex("\\d").containsMatchIn(it.first) }
        val desde = txt(p, "desde"); val hasta = txt(p, "hasta")   // "2026-09"
        if (desde.isNotBlank() && hasta.isNotBlank()) {
            // Una fila por mes: 1/9/2026 · monto · dato · fuente
            var m = LocalDate.parse("$desde-01"); val fin = LocalDate.parse("$hasta-01"); val hoy = LocalDate.now(ZoneId.of("America/Argentina/Buenos_Aires"))
            encabezado = listOf("Fecha", "Monto", "Dato", "Fuente", "Link"); filas = mutableListOf(); tituloTabla = tema
            var n = 0
            while (!m.isAfter(fin) && n++ < 24) {
                val mes = MESES[m.monthValue - 1]
                val fecha = "1/${m.monthValue}/${m.year}"
                if (m.isAfter(hoy)) { filas!! += listOf(fecha, "", "Todavía no hay datos de $mes ${m.year}", "", ""); m = m.plusMonths(1); continue }
                val delMes = datos.firstOrNull { Herramientas.norm(it.first).contains(mes) && (it.first.contains(m.year.toString()) || !Regex("\\b20\\d\\d\\b").containsMatchIn(it.first)) }
                    ?: datos.firstOrNull { Herramientas.norm(it.first).contains(mes) }
                filas!! += if (delMes != null) listOf(fecha, MONTO.find(delMes.first)?.value ?: "", delMes.first, delMes.second.fuente.ifBlank { delMes.second.titulo }, delMes.second.url)
                           else listOf(fecha, "", "No encontré un dato publicado de $mes ${m.year}", "", "")
                m = m.plusMonths(1)
            }
        } else {
            encabezado = listOf("Dato", "Monto", "Fuente", "Link"); tituloTabla = tema
            filas = datos.take(num(p, "max", 30)).map { listOf(it.first, MONTO.find(it.first)?.value ?: "", it.second.fuente.ifBlank { it.second.titulo }, it.second.url) }.toMutableList()
        }
        filas?.forEach { r -> lineas += "• " + r.filter { it.isNotBlank() && !it.startsWith("http") }.joinToString(" — ") }
    }

    private fun texto(p: Map<*, *>) {
        val elegidas = oracionesConDatos().ifEmpty {
            textos.flatMap { (t, r) -> t.split(Regex("(?<=[.!?])\\s+")).filter { it.length in 40..400 }.take(3).map { Triple(it, r, 1) } } }.take(num(p, "max", 8))
        elegidas.forEach { lineas += "• ${it.first}" }
        if (encabezado == null) { encabezado = listOf("Texto", "Fuente", "Link"); filas = elegidas.map { listOf(it.first, it.second.fuente.ifBlank { it.second.titulo }, it.second.url) }.toMutableList(); tituloTabla = tema }
    }

    // ---------- Lo que se entrega ----------
    private fun salida(p: Map<*, *>): Agentes.Res {
        val formato = txt(p, "formato", if (presentacion != null) "pptx" else "mensaje")
        val titulo = txt(p, "titulo", tema.replaceFirstChar { it.uppercase() })
        val hoy = LocalDate.now(ZoneId.of("America/Argentina/Buenos_Aires"))
        val fuentes = (textos.map { it.second } + resultados).filter { it.url.startsWith("http") }.distinctBy { it.url }.take(6)
        val pieFuentes = if (fuentes.isNotEmpty()) "\n\nFuentes:\n" + fuentes.joinToString("\n") { "• ${it.titulo.take(70)} — ${it.url}" } else ""
        val nombre = Herramientas.norm(titulo).replace(Regex("[^a-z0-9ñ ]"), "").trim().split(" ").take(6).joinToString("-").ifBlank { "iara" }
        if (formato == "pptx" && presentacion != null) {
            val n = (presentacion!!["diapositivas"] as? List<*>)?.size ?: 0
            return Agentes.Res("Listo, armé el PowerPoint «$titulo» con $n diapositivas 📽️\nTocá «Descargar» para bajarlo. Las fotos y textos son de Wikipedia (están en la última diapositiva).", presentacion = presentacion, imagenes = emptyList())
        }
        if (lineas.isEmpty() && imagenes.isEmpty()) return Agentes.Res("Hice todos los pasos, pero no encontré nada sobre «$tema» 😕 Probá con otras palabras o menos filtros.")
        val estilo = (p["estilo"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }
        return when (formato) {
            "excel" -> Agentes.Res("Listo, te armé el Excel «$titulo» con ${filas?.size ?: lineas.size} filas (actualizado el $hoy) 📊" + if (fuentes.isEmpty()) "" else "\nSon datos de internet: si es para algo importante, chequealos con la fuente oficial.",
                archivo = mapOf("nombre" to "$nombre.xlsx", "tipo" to "xlsx", "titulo" to titulo, "estilo" to estilo,
                    "filas" to (listOfNotNull(encabezado) + (filas ?: lineas.map { listOf(it.removePrefix("• ")) })).map { r -> r.joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') } }))
            "txt" -> Agentes.Res("Listo, te armé el .txt «$titulo» (actualizado el $hoy) 📄",
                archivo = mapOf("nombre" to "$nombre.txt", "tipo" to "txt", "contenido" to "$titulo\n${"=".repeat(minOf(60, titulo.length))}\n\n${lineas.joinToString("\n")}$pieFuentes\n\nArmado por Iara el $hoy\n"))
            else -> Agentes.Res(("$titulo\n\n" + lineas.joinToString("\n")).take(8000) + (if (formato == "mensaje" && lineas.none { it.contains("http") }) pieFuentes else ""), imagenes = imagenes)
        }
    }
}

/** Arma el contenido de un PowerPoint desde Wikipedia: una diapositiva por parte, con texto e imagen. */
class Presentacion(private val h: Herramientas) {
    private val PALETAS = mapOf(
        "violeta" to listOf("1E1B4B", "8B5CF6", "FFFFFF", "EDE9FE"), "verde" to listOf("14351F", "22A35A", "FFFFFF", "E3F5E9"),
        "azul" to listOf("0B2545", "2F80ED", "FFFFFF", "E3EEFC"), "naranja" to listOf("3B1F0B", "F2994A", "FFFFFF", "FDEBDC"),
        "noche" to listOf("0B0D1A", "22D3EE", "FFFFFF", "1B2036"))

    private fun json(url: String) = JSONObject(h.bajar(url))

    suspend fun armar(tema: String, pedidas: List<Map<*, *>>, paleta: String, avance: suspend (String) -> Unit): Map<String, Any?> {
        avance("buscando «$tema» en Wikipedia…")
        val r = h.buscar(tema, 5).firstOrNull { it.fuente == "Wikipedia" } ?: throw IllegalStateException("No encontré «$tema» en Wikipedia")
        val titulo = r.titulo
        val base = "https://es.wikipedia.org/w/api.php?format=json&formatversion=2&"
        val ext = json(base + "action=query&prop=extracts&explaintext=1&exsectionformat=wiki&redirects=1&titles=" + Herramientas.enc(titulo))
            .getJSONObject("query").getJSONArray("pages").getJSONObject(0).optString("extract")
        // Secciones: "== Hábitat ==" -> texto
        val secciones = linkedMapOf<String, String>()
        var actual = "__intro"; val buf = StringBuilder()
        for (l in ext.lines()) {
            val m = Regex("^=+\\s*(.+?)\\s*=+$").find(l.trim())
            if (m != null) { secciones[actual] = (secciones[actual] ?: "") + buf.toString(); buf.setLength(0); actual = m.groupValues[1] } else buf.append(l).append('\n')
        }
        secciones[actual] = (secciones[actual] ?: "") + buf.toString()
        avance("eligiendo las imágenes…")
        val imgs = imagenesDe(titulo)
        val usadas = mutableSetOf<String>()
        fun oraciones(t: String, max: Int) = t.replace(Regex("\\s+"), " ").split(Regex("(?<=[.!?])\\s+(?=[A-ZÁÉÍÓÚÑ¿0-9])")).map { it.trim() }
            .filter { it.length in 35..260 && !it.contains("http") }.take(max)
        fun imagenPara(claves: List<String>): Map<String, Any?>? {
            val libre = imgs.filter { it.url !in usadas }
            val x = libre.firstOrNull { i -> claves.any { c -> Herramientas.norm(i.titulo).contains(Herramientas.norm(c).take(5)) } } ?: libre.firstOrNull() ?: return null
            usadas += x.url
            return mapOf("url" to x.miniatura.ifBlank { x.url }, "autor" to x.autor.take(60), "licencia" to x.licencia.take(30))
        }
        val diapos = mutableListOf<Map<String, Any?>>()
        // Portada
        diapos += mapOf("tipo" to "portada", "titulo" to titulo, "puntos" to oraciones(secciones["__intro"] ?: "", 1), "imagen" to imagenPara(listOf(titulo)))
        val pedidasOk = pedidas.ifEmpty { listOf(mapOf("titulo" to "¿Qué es?", "claves" to listOf("__intro"))) }
        for (d in pedidasOk) {
            val tit = d["titulo"] as? String ?: continue
            val claves = (d["claves"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList()
            val texto = if (claves.contains("__intro")) secciones["__intro"] ?: ""
                else secciones.entries.filter { (k, _) -> claves.any { c -> Herramientas.norm(k).contains(Herramientas.norm(c)) } }.joinToString("\n") { it.value }
                    .ifBlank { ext.split(Regex("(?<=[.!?])\\s+")).filter { o -> claves.any { c -> Herramientas.norm(o).contains(Herramientas.norm(c)) } }.joinToString(" ") }
            val puntos = oraciones(texto, 4)
            if (puntos.isEmpty()) continue
            diapos += mapOf("tipo" to "contenido", "titulo" to tit, "puntos" to puntos, "imagen" to imagenPara(claves + tit))
        }
        val url = "https://es.wikipedia.org/wiki/" + Herramientas.enc(titulo.replace(' ', '_'))
        val creditos = diapos.mapNotNull { (it["imagen"] as? Map<*, *>)?.let { i -> "Foto: ${i["autor"]} (${i["licencia"]}), Wikimedia Commons" } }.distinct()
        diapos += mapOf("tipo" to "fuentes", "titulo" to "Fuentes", "puntos" to listOf("Texto: artículo «$titulo» de Wikipedia — $url (CC BY-SA 4.0)") + creditos.take(8), "imagen" to null)
        val auto = when {
            Regex("especie|animal|mamifero|ave |reptil|planta|arbol|genero|familia de").containsMatchIn(Herramientas.norm(secciones["__intro"]?.take(300) ?: "")) -> "verde"
            Regex("planeta|estrella|galaxia|espacio|astronom").containsMatchIn(Herramientas.norm(secciones["__intro"]?.take(300) ?: "")) -> "noche"
            Regex("oceano|mar |lago|rio |agua").containsMatchIn(Herramientas.norm(secciones["__intro"]?.take(300) ?: "")) -> "azul"
            else -> "violeta"
        }
        val colores = PALETAS[if (paleta == "auto" || paleta !in PALETAS) auto else paleta]!!
        return mapOf("titulo" to titulo, "paleta" to mapOf("oscuro" to colores[0], "acento" to colores[1], "claro" to colores[2], "suave" to colores[3]), "diapositivas" to diapos, "fuente" to url)
    }

    private fun imagenesDe(titulo: String): List<Herramientas.Imagen> {
        val base = "https://es.wikipedia.org/w/api.php?format=json&formatversion=2&"
        return try {
            val j = json(base + "action=query&generator=images&gimlimit=40&prop=imageinfo&iiprop=url%7Csize%7Cextmetadata&iiurlwidth=900&redirects=1&titles=" + Herramientas.enc(titulo))
            val pages = j.optJSONObject("query")?.optJSONArray("pages") ?: JSONArray()
            (0 until pages.length()).mapNotNull { i ->
                val p = pages.getJSONObject(i); val ii = p.optJSONArray("imageinfo")?.optJSONObject(0) ?: return@mapNotNull null
                val nombre = p.optString("title")
                if (!Regex("\\.(jpe?g|png)$", RegexOption.IGNORE_CASE).containsMatchIn(nombre) || Regex("(?i)icon|logo|flag|bandera|escudo|commons-|wiki|symbol|question|edit|red_pog|padlock").containsMatchIn(nombre)) return@mapNotNull null
                if (ii.optInt("width") < 300) return@mapNotNull null
                val meta = ii.optJSONObject("extmetadata")
                Herramientas.Imagen(ii.optString("url"), ii.optString("thumburl", ii.optString("url")), nombre.substringAfter(':').substringBeforeLast('.'),
                    Herramientas.sinHtml(meta?.optJSONObject("Artist")?.optString("value") ?: "desconocido"), meta?.optJSONObject("LicenseShortName")?.optString("value") ?: "", ii.optString("descriptionurl"), ii.optInt("width"), ii.optInt("height"))
            }.sortedByDescending { if (it.ancho > it.alto) 1 else 0 }
        } catch (e: Exception) { Registro.anotar("   imágenes del artículo: ${e.message}"); emptyList() }
    }
}
