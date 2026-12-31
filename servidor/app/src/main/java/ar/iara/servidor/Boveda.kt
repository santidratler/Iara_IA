package ar.iara.servidor

import android.content.Context
import android.os.StatFs
import java.io.File

/**
 * El almacenamiento del servidor: 50 GB repartidos en partes, todo cifrado con AES-256.
 * Cada parte tiene su límite; si se pasa, se borra lo más viejo de esa parte.
 * Además nunca deja menos de 20 GB libres para Android.
 */
class Boveda(private val ctx: Context) {
    private val raiz = File(ctx.filesDir, "boveda").apply { mkdirs() }

    private fun carpeta(parte: String) = File(raiz, if (Config.CUOTAS_GB.containsKey(parte)) parte else "otros").apply { mkdirs() }

    fun usado(parte: String): Long = carpeta(parte).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    fun usadoTotal(): Long = raiz.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    fun libreCelu(): Long = StatFs(ctx.filesDir.absolutePath).availableBytes
    fun totalCelu(): Long = StatFs(ctx.filesDir.absolutePath).totalBytes

    /** Guarda cifrado. Devuelve false si no hay lugar (y no se pudo hacer lugar). */
    fun guardar(parte: String, nombre: String, datos: ByteArray): Boolean {
        val cifrado = Cripto.cifrar(datos)
        val limite = (Config.CUOTAS_GB[parte] ?: 1L) * Config.GB
        if (cifrado.size > limite) return false
        if (libreCelu() - cifrado.size < Config.LIBRE_ANDROID_GB * Config.GB) {
            Registro.anotar("⚠️ Sin lugar: quedan menos de ${Config.LIBRE_ANDROID_GB} GB libres en el celu; no se guardó $parte/$nombre")
            return false
        }
        hacerLugar(parte, limite - cifrado.size)
        val f = File(carpeta(parte), nombre.replace(Regex("[^\\w.\\-]"), "_") + ".bin")
        f.writeBytes(cifrado)
        return true
    }

    fun leer(parte: String, nombre: String): ByteArray? {
        val f = File(carpeta(parte), nombre.replace(Regex("[^\\w.\\-]"), "_") + ".bin")
        return if (f.exists()) try { Cripto.descifrar(f.readBytes()) } catch (e: Exception) { null } else null
    }

    fun archivos(parte: String): List<File> = carpeta(parte).listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: emptyList()

    /** Borra lo más viejo de la parte hasta que entre en `maximo` bytes. */
    fun hacerLugar(parte: String, maximo: Long) {
        var total = usado(parte)
        for (f in archivos(parte)) {
            if (total <= maximo) break
            total -= f.length(); f.delete()
        }
    }
}
