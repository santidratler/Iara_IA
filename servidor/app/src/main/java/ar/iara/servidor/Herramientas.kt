package ar.iara.servidor

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer

/**
 * Las ÚNICAS herramientas que puede usar un agente (lista permitida).
 * Solo leen información pública: no pueden borrar, comprar, mandar mensajes, iniciar sesión ni tocar el celu.
 * Usan fuentes que permiten programas (APIs oficiales y gratis). Si algo pide captcha, no se esquiva.
 */
class Herramientas(private val limite: Limites) {
    data class Resultado(val titulo: String, val url: String, val resumen: String, val fuente: String)
    data class Imagen(val url: String, val miniatura: String, val titulo: String, val autor: String, val licencia: String, val pagina: String, val ancho: Int, val alto: Int)

    /** Topes para que ningún agente se vaya de mambo. */
    class Limites(val maxPasos: Int = 60, val maxLecturas: Int = 20, val maxBytes: Long = 50L * 1024 * 1024) {
        var pasos = 0; var lecturas = 0; var bytes = 0L
        fun paso() { if (++pasos > maxPasos) throw IllegalStateException("Llegué al límite de $maxPasos pasos") }
    }

    companion object {
        const val UA = "IaraServidor/1.1 (asistente personal; https://santidratler.github.io/Iara_IA/)"
        fun norm(s: String): String = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
        fun sinHtml(h: String): String = h.replace(Regex("(?is)<(script|style|noscript|svg|head)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</p>|</li>|</h[1-6]>|</tr>"), "\n").replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
            .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: "" }
            .replace(Regex("\\[\\d+\\]"), "").replace(Regex("[ \\t]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n").trim()
    }

    // ---------- Internet (solo leer, solo sitios públicos) ----------
    private fun esPublico(u: URL): Boolean {
        if (u.protocol != "https" && u.protocol != "http") return false
        return try { InetAddress.getAllByName(u.host).none { it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isAnyLocalAddress } } catch (e: Exception) { false }
    }

    fun bajar(url: String, maxBytes: Int = 2_000_000, cabeceras: Map<String, String> = emptyMap()): String {
        limite.paso()
        var u = URL(url); var saltos = 0
        while (true) {
            if (!esPublico(u)) throw IllegalStateException("Sitio no permitido")
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 15000; c.readTimeout = 20000
            c.setRequestProperty("User-Agent", UA); c.setRequestProperty("Accept-Language", "es-AR,es;q=0.9,en;q=0.5")
            cabeceras.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = c.responseCode
            if (code in 300..399 && saltos++ < 5) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); continue }
            if (code == 429 || code == 403) throw IllegalStateException("El sitio ${u.host} no me dejó entrar ($code)")
            if (code !in 200..299) throw IllegalStateException("${u.host} respondió $code")
            val datos = c.inputStream.use { i -> val b = java.io.ByteArrayOutputStream(); val buf = ByteArray(16384); var n: Int
                while (i.read(buf).also { n = it } > 0 && b.size() < maxBytes) b.write(buf, 0, n); b.toByteArray() }
            c.disconnect()
            limite.bytes += datos.size
            if (limite.bytes > limite.maxBytes) throw IllegalStateException("Llegué al límite de datos bajados")
            val cs = Regex("charset=([\\w-]+)").find(c.contentType ?: "")?.groupValues?.get(1) ?: "UTF-8"
            return String(datos, charset(cs))
        }
    }
    private fun json(url: String) = JSONObject(bajar(url))

    // ---------- Buscador propio (sin créditos) ----------
    fun buscar(q: String, max: Int = 10): List<Resultado> {
        val out = mutableListOf<Resultado>()
        try {   // Wikipedia en español
            val j = json("https://es.wikipedia.org/w/api.php?action=query&list=search&srsearch=${enc(q)}&srlimit=5&format=json&utf8=1")
            val a = j.getJSONObject("query").getJSONArray("search")
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); val t = o.getString("title")
                out += Resultado(t, "https://es.wikipedia.org/wiki/" + enc(t.replace(' ', '_')), sinHtml(o.optString("snippet")), "Wikipedia") }
        } catch (e: Exception) { Registro.anotar("   buscar/Wikipedia: ${e.message}") }
        try {   // DuckDuckGo (respuestas instantáneas, API oficial)
            val j = json("https://api.duckduckgo.com/?q=${enc(q)}&format=json&no_html=1&skip_disambig=1&kl=ar-es")
            val abs = j.optString("AbstractText"); if (abs.isNotBlank()) out += Resultado(j.optString("Heading", q), j.optString("AbstractURL"), abs, "DuckDuckGo")
            val rel = j.optJSONArray("RelatedTopics") ?: JSONArray()
            for (i in 0 until minOf(rel.length(), 4)) { val o = rel.optJSONObject(i) ?: continue; if (o.has("FirstURL")) out += Resultado(o.optString("Text").take(80), o.getString("FirstURL"), o.optString("Text"), "DuckDuckGo") }
        } catch (e: Exception) { Registro.anotar("   buscar/DuckDuckGo: ${e.message}") }
        try {   // Marginalia (buscador independiente, API pública)
            val j = JSONObject(bajar("https://api2.marginalia-search.com/search?query=${enc(q)}&count=8", cabeceras = mapOf("API-Key" to "public")))
            val a = j.optJSONArray("results") ?: JSONArray()
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); out += Resultado(o.optString("title"), o.optString("url"), o.optString("description"), "Marginalia") }
        } catch (e: Exception) { Registro.anotar("   buscar/Marginalia: ${e.message}") }
        return out.filter { it.url.startsWith("http") }.distinctBy { it.url.substringBefore('#').trimEnd('/') }.take(max)
    }

    fun leerPagina(url: String): String {
        if (++limite.lecturas > limite.maxLecturas) throw IllegalStateException("Llegué al límite de páginas leídas")
        if (url.contains("wikipedia.org/wiki/")) {   // Wikipedia: texto limpio por su API
            val host = URL(url).host; val titulo = java.net.URLDecoder.decode(url.substringAfter("/wiki/").substringBefore('#'), "UTF-8")
            val j = json("https://$host/w/api.php?action=query&prop=extracts&explaintext=1&exsectionformat=plain&titles=${enc(titulo)}&format=json&formatversion=2")
            return j.getJSONObject("query").getJSONArray("pages").getJSONObject(0).optString("extract").take(60000)
        }
        return sinHtml(bajar(url)).take(60000)
    }

    fun wikiResumen(tema: String): Resultado? {
        val r = buscar(tema, 3).firstOrNull { it.fuente == "Wikipedia" } ?: return null
        val j = json("https://es.wikipedia.org/api/rest_v1/page/summary/" + enc(r.titulo.replace(' ', '_')))
        return Resultado(j.optString("title", r.titulo), r.url, j.optString("extract"), "Wikipedia")
    }

    // ---------- Imágenes con licencia libre ----------
    fun imagenes(q: String, cantidad: Int, orientacion: String?): List<Imagen> {
        val out = mutableListOf<Imagen>()
        try {
            val j = json("https://api.openverse.org/v1/images/?q=${enc(q)}&page_size=40&mature=false")
            val a = j.optJSONArray("results") ?: JSONArray()
            for (i in 0 until a.length()) { val o = a.getJSONObject(i)
                out += Imagen(o.optString("url"), o.optString("thumbnail", o.optString("url")), o.optString("title"), o.optString("creator", "desconocido"),
                    (o.optString("license") + " " + o.optString("license_version")).trim().uppercase(), o.optString("foreign_landing_url"), o.optInt("width"), o.optInt("height")) }
        } catch (e: Exception) { Registro.anotar("   imágenes/Openverse: ${e.message}") }
        try {
            val j = json("https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrsearch=${enc("$q filetype:bitmap")}&gsrnamespace=6&gsrlimit=30&prop=imageinfo&iiprop=url%7Csize%7Cextmetadata&iiurlwidth=400&format=json&formatversion=2")
            val pages = j.optJSONObject("query")?.optJSONArray("pages") ?: JSONArray()
            for (i in 0 until pages.length()) { val p = pages.getJSONObject(i); val ii = p.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
                val meta = ii.optJSONObject("extmetadata")
                out += Imagen(ii.optString("url"), ii.optString("thumburl", ii.optString("url")), p.optString("title").removePrefix("File:").substringBeforeLast('.'),
                    sinHtml(meta?.optJSONObject("Artist")?.optString("value") ?: "desconocido").take(60), meta?.optJSONObject("LicenseShortName")?.optString("value") ?: "Wikimedia Commons",
                    ii.optString("descriptionurl"), ii.optInt("width"), ii.optInt("height")) }
        } catch (e: Exception) { Registro.anotar("   imágenes/Commons: ${e.message}") }
        return out.filter { it.url.startsWith("http") && it.ancho > 0 }
            .filter { when (orientacion) { "horizontal" -> it.ancho > it.alto * 1.1; "vertical" -> it.alto > it.ancho * 1.1; else -> true } }
            .distinctBy { it.url }.take(cantidad)
    }

    // ---------- Listas y tablas de Wikipedia (para .txt y Excel) ----------
    fun tablaWikipedia(tema: String): Pair<String, List<List<String>>>? {
        val cands = buscar("$tema anexo lista", 8).filter { it.fuente == "Wikipedia" }
        val elegido = cands.firstOrNull { norm(it.titulo).startsWith("anexo") || norm(it.titulo).contains("lista") } ?: cands.firstOrNull() ?: return null
        val j = json("https://es.wikipedia.org/w/api.php?action=parse&page=${enc(elegido.titulo)}&prop=text&format=json&formatversion=2&disabletoc=1")
        val html = j.getJSONObject("parse").getString("text")
        val filas = mutableListOf<List<String>>()
        Regex("(?is)<table[^>]*wikitable[^>]*>(.*?)</table>").findAll(html).forEach { t ->
            Regex("(?is)<tr[^>]*>(.*?)</tr>").findAll(t.groupValues[1]).forEach { tr ->
                val celdas = Regex("(?is)<t[hd][^>]*>(.*?)</t[hd]>").findAll(tr.groupValues[1]).map { sinHtml(it.groupValues[1]).replace("\n", " ").trim() }.toList()
                if (celdas.any { it.isNotBlank() }) filas += celdas
            }
        }
        if (filas.size < 2) {   // sin tablas: se usan los ítems de las listas
            Regex("(?is)<li[^>]*>(.*?)</li>").findAll(html).map { sinHtml(it.groupValues[1]).lines().first().trim() }
                .filter { it.length in 2..140 && !it.startsWith("↑") }.forEach { filas += listOf(it) }
        }
        return if (filas.isEmpty()) null else elegido.titulo to filas
    }

    // ---------- Datos ----------
    fun dolar(): List<Triple<String, Double?, Double?>> {
        val a = JSONArray(bajar("https://dolarapi.com/v1/dolares"))
        return (0 until a.length()).map { val o = a.getJSONObject(it); Triple(o.optString("nombre"), o.optDouble("compra").takeIf { v -> !v.isNaN() }, o.optDouble("venta").takeIf { v -> !v.isNaN() }) }
    }

    data class Clima(val lugar: String, val temp: Double, val sensacion: Double, val viento: Double, val rafagas: Double, val maxima: Double, val minima: Double, val lluvia: Int, val vientoMaxHoy: Double, val descripcion: String)
    fun clima(lugar: String): Clima {
        val g = json("https://geocoding-api.open-meteo.com/v1/search?name=${enc(lugar)}&count=1&language=es").optJSONArray("results")?.optJSONObject(0)
            ?: throw IllegalStateException("No encontré el lugar \"$lugar\"")
        val j = json("https://api.open-meteo.com/v1/forecast?latitude=${g.getDouble("latitude")}&longitude=${g.getDouble("longitude")}&current=temperature_2m,apparent_temperature,wind_speed_10m,wind_gusts_10m,weather_code&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,wind_speed_10m_max&forecast_days=1&timezone=auto&wind_speed_unit=kn")
        if (j.has("error")) throw IllegalStateException("El servicio del clima no responde")
        val c = j.getJSONObject("current"); val d = j.getJSONObject("daily")
        val cod = c.optInt("weather_code")
        val desc = when (cod) { 0 -> "despejado"; 1, 2 -> "algo nublado"; 3 -> "nublado"; 45, 48 -> "con niebla"; in 51..67 -> "con lluvia"; in 71..77 -> "con nieve"; in 80..82 -> "con chaparrones"; in 95..99 -> "con tormenta"; else -> "variable" }
        return Clima(g.getString("name"), c.getDouble("temperature_2m"), c.getDouble("apparent_temperature"), c.getDouble("wind_speed_10m"), c.getDouble("wind_gusts_10m"),
            d.getJSONArray("temperature_2m_max").getDouble(0), d.getJSONArray("temperature_2m_min").getDouble(0), d.getJSONArray("precipitation_probability_max").optInt(0), d.getJSONArray("wind_speed_10m_max").getDouble(0), desc)
    }

    /** Titulares de noticias (feed RSS público de Google Noticias, hecho para que lo lean programas). */
    fun noticias(q: String?, max: Int = 8): List<Resultado> {
        val url = if (q.isNullOrBlank()) "https://news.google.com/rss?hl=es-419&gl=AR&ceid=AR:es-419" else "https://news.google.com/rss/search?q=${enc(q)}&hl=es-419&gl=AR&ceid=AR:es-419"
        val xml = bajar(url)
        return Regex("(?is)<item>(.*?)</item>").findAll(xml).take(max).map { m ->
            val it = m.groupValues[1]
            fun tag(t: String) = Regex("(?is)<$t[^>]*>(.*?)</$t>").find(it)?.groupValues?.get(1)?.replace(Regex("<!\\[CDATA\\[|]]>"), "")?.let { s -> sinHtml(s) } ?: ""
            Resultado(tag("title"), tag("link"), tag("pubDate"), tag("source").ifBlank { "Google Noticias" })
        }.toList()
    }
}
