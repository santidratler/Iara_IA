package ar.iara.servidor

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

/** AES-256-GCM con la llave guardada en la caja fuerte del chip del celu (Android Keystore). */
object Cripto {
    private const val ALIAS = "iara_boveda_aes256"

    private fun llave(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    /** Devuelve: 12 bytes de IV + datos cifrados (con su etiqueta de autenticidad). */
    fun cifrar(datos: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, llave())
        return c.iv + c.doFinal(datos)
    }

    fun descifrar(todo: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, llave(), GCMParameterSpec(128, todo, 0, 12))
        return c.doFinal(todo, 12, todo.size - 12)
    }

    // ---------- Preferencias cifradas (cuenta del servidor, contraseña de la app, etc.) ----------
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("iara_seguro", Context.MODE_PRIVATE)

    fun guardar(ctx: Context, clave: String, valor: String?) {
        val p = prefs(ctx).edit()
        if (valor == null) p.remove(clave)
        else p.putString(clave, Base64.encodeToString(cifrar(valor.toByteArray()), Base64.NO_WRAP))
        p.apply()
    }

    fun leer(ctx: Context, clave: String): String? = try {
        prefs(ctx).getString(clave, null)?.let { String(descifrar(Base64.decode(it, Base64.NO_WRAP))) }
    } catch (e: Exception) { null }

    // ---------- Contraseña de la app ----------
    private const val CARACTERES = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789#%+=?!"

    /** 10 caracteres al azar (sin los que se confunden, como 0/O o l/1). */
    fun generarContrasena(): String {
        val r = SecureRandom()
        while (true) {
            val s = (1..10).map { CARACTERES[r.nextInt(CARACTERES.length)] }.joinToString("")
            if (s.any { it.isUpperCase() } && s.any { it.isLowerCase() } && s.any { it.isDigit() }) return s
        }
    }

    fun hashContrasena(clave: String, sal: ByteArray): String {
        val spec = PBEKeySpec(clave.toCharArray(), sal, 120_000, 256)
        val h = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return Base64.encodeToString(h, Base64.NO_WRAP)
    }

    fun ponerContrasena(ctx: Context, clave: String) {
        val sal = ByteArray(16).also { SecureRandom().nextBytes(it) }
        guardar(ctx, "app_sal", Base64.encodeToString(sal, Base64.NO_WRAP))
        guardar(ctx, "app_hash", hashContrasena(clave, sal))
    }

    fun contrasenaCorrecta(ctx: Context, clave: String): Boolean {
        val sal = leer(ctx, "app_sal") ?: return false
        val hash = leer(ctx, "app_hash") ?: return false
        return MessageDigest.isEqual(hashContrasena(clave, Base64.decode(sal, Base64.NO_WRAP)).toByteArray(), hash.toByteArray())
    }
}
