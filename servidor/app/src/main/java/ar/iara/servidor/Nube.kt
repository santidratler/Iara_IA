package ar.iara.servidor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Firebase por su API web: inicio de sesión de la cuenta "servidor" y lectura/escritura en Firestore. */
class Nube(private val ctx: Context) {
    private var idToken: String? = null
    private var vence = 0L
    var uid: String? = null; private set

    private fun pedir(url: String, metodo: String, cuerpo: String?, tipo: String = "application/json", token: String? = null): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = if (metodo == "PATCH") "POST" else metodo
        if (metodo == "PATCH") c.setRequestProperty("X-HTTP-Method-Override", "PATCH")
        c.connectTimeout = 15000; c.readTimeout = 20000
        c.setRequestProperty("Referer", Config.REFERER)
        c.setRequestProperty("Content-Type", tipo)
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        if (cuerpo != null) { c.doOutput = true; c.outputStream.use { it.write(cuerpo.toByteArray()) } }
        val code = c.responseCode
        val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect()
        return code to txt
    }

    /** Prueba la cuenta y, si anda, la deja guardada cifrada. */
    fun iniciarSesion(email: String, clave: String): String? {
        val (code, txt) = pedir("https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=${Config.API_KEY}", "POST",
            JSONObject().put("email", email).put("password", clave).put("returnSecureToken", true).toString())
        if (code != 200) {
            val msg = try { JSONObject(txt).getJSONObject("error").getString("message") } catch (e: Exception) { "error $code" }
            return when {
                msg.contains("INVALID") || msg.contains("PASSWORD") -> "Mail o contraseña incorrectos"
                msg.contains("REFERER") || msg.contains("blocked") -> "La clave de Firebase bloqueó al servidor (restricción de la apiKey)"
                else -> msg
            }
        }
        val j = JSONObject(txt)
        idToken = j.getString("idToken"); uid = j.getString("localId")
        vence = System.currentTimeMillis() + (j.optString("expiresIn", "3600").toLong() - 120) * 1000
        Cripto.guardar(ctx, "cuenta_email", email)
        Cripto.guardar(ctx, "cuenta_refresh", j.getString("refreshToken"))
        return null
    }

    private fun token(): String {
        idToken?.let { if (System.currentTimeMillis() < vence) return it }
        val refresh = Cripto.leer(ctx, "cuenta_refresh") ?: throw IllegalStateException("El servidor no tiene cuenta configurada")
        val (code, txt) = pedir("https://securetoken.googleapis.com/v1/token?key=${Config.API_KEY}", "POST",
            "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(refresh, "UTF-8"), "application/x-www-form-urlencoded")
        if (code != 200) throw IllegalStateException("No pude renovar la sesión ($code)")
        val j = JSONObject(txt)
        idToken = j.getString("id_token"); uid = j.getString("user_id")
        vence = System.currentTimeMillis() + (j.optString("expires_in", "3600").toLong() - 120) * 1000
        Cripto.guardar(ctx, "cuenta_refresh", j.getString("refresh_token"))
        return idToken!!
    }

    private fun urlDoc(ruta: String) = "https://firestore.googleapis.com/v1/projects/${Config.PROYECTO}/databases/(default)/documents/$ruta"

    /** Escribe (mezclando) los campos dados en el documento. */
    fun escribir(ruta: String, datos: Map<String, Any?>) {
        val mascara = datos.keys.joinToString("&") { "updateMask.fieldPaths=" + URLEncoder.encode(it, "UTF-8") }
        val cuerpo = JSONObject().put("fields", aCampos(datos)).toString()
        val (code, txt) = pedir(urlDoc(ruta) + "?" + mascara, "PATCH", cuerpo, token = token())
        if (code !in 200..299) throw IllegalStateException("Firestore $code: ${txt.take(160)}")
    }

    /** Lee un documento. Devuelve null si no existe. */
    fun leer(ruta: String): Map<String, Any?>? {
        val (code, txt) = pedir(urlDoc(ruta), "GET", null, token = token())
        if (code == 404) return null
        if (code !in 200..299) throw IllegalStateException("Firestore $code: ${txt.take(160)}")
        return deCampos(JSONObject(txt).optJSONObject("fields") ?: JSONObject())
    }

    /** Busca documentos de una colección con un filtro y ordenados por ese campo. Devuelve (id, campos). */
    fun consultar(coleccion: String, campo: String, op: String, valor: Any?, limite: Int): List<Pair<String, Map<String, Any?>>> {
        val q = JSONObject().put("structuredQuery", JSONObject()
            .put("from", JSONArray().put(JSONObject().put("collectionId", coleccion)))
            .put("where", JSONObject().put("fieldFilter", JSONObject().put("field", JSONObject().put("fieldPath", campo)).put("op", op).put("value", aValor(valor))))
            .put("orderBy", JSONArray().put(JSONObject().put("field", JSONObject().put("fieldPath", campo)).put("direction", "ASCENDING")))
            .put("limit", limite))
        val (code, txt) = pedir("https://firestore.googleapis.com/v1/projects/${Config.PROYECTO}/databases/(default)/documents:runQuery", "POST", q.toString(), token = token())
        if (code !in 200..299) throw IllegalStateException("Firestore $code: ${txt.take(160)}")
        val a = JSONArray(txt)
        return (0 until a.length()).mapNotNull { a.getJSONObject(it).optJSONObject("document") }
            .map { d -> d.getString("name").substringAfterLast('/') to deCampos(d.optJSONObject("fields") ?: JSONObject()) }
    }

    // ---------- Conversión al formato de Firestore ----------
    private fun aValor(v: Any?): JSONObject = when (v) {
        null -> JSONObject().put("nullValue", JSONObject.NULL)
        is Boolean -> JSONObject().put("booleanValue", v)
        is Int, is Long -> JSONObject().put("integerValue", v.toString())
        is Float, is Double -> JSONObject().put("doubleValue", (v as Number).toDouble())
        is Map<*, *> -> JSONObject().put("mapValue", JSONObject().put("fields", aCampos(v.entries.associate { it.key.toString() to it.value })))
        is List<*> -> JSONObject().put("arrayValue", JSONObject().put("values", JSONArray(v.map { aValor(it) })))
        else -> JSONObject().put("stringValue", v.toString())
    }
    private fun aCampos(m: Map<String, Any?>) = JSONObject().apply { m.forEach { (k, v) -> put(k, aValor(v)) } }
    private fun deValor(j: JSONObject): Any? = when {
        j.has("stringValue") -> j.getString("stringValue")
        j.has("integerValue") -> j.getString("integerValue").toLong()
        j.has("doubleValue") -> j.getDouble("doubleValue")
        j.has("booleanValue") -> j.getBoolean("booleanValue")
        j.has("timestampValue") -> j.getString("timestampValue")
        j.has("mapValue") -> deCampos(j.getJSONObject("mapValue").optJSONObject("fields") ?: JSONObject())
        j.has("arrayValue") -> j.getJSONObject("arrayValue").optJSONArray("values")?.let { a -> (0 until a.length()).map { deValor(a.getJSONObject(it)) } } ?: emptyList<Any?>()
        else -> null
    }
    private fun deCampos(f: JSONObject): Map<String, Any?> = f.keys().asSequence().associateWith { deValor(f.getJSONObject(it)) }
}
