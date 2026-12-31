package ar.iara.servidor

/** Datos fijos del servidor. La apiKey de Firebase es pública (la misma que usa la app web de Iara). */
object Config {
    const val API_KEY = "AIzaSyBpZ4uVVzGVjj08vE4b6DdOvkbw1yHle1A"
    const val PROYECTO = "iara-ia-ce41f"
    const val REFERER = "https://santidratler.github.io/"      // la clave está restringida a la web de Iara
    const val URL_VERSION = "https://raw.githubusercontent.com/santidratler/Iara_IA/main/servidor/version.json"

    const val LATIDO_SEG = 30L                 // cada cuánto avisa "estoy vivo"
    const val TEMP_MAX = 42.0                  // °C: arriba de esto se pausa (protector de batería)
    const val TEMP_OK = 38.0                   // °C: debajo de esto vuelve a andar
    const val BATERIA_MIN = 30                 // %: si está desenchufado y baja de esto, se pausa
    const val GB = 1024L * 1024L * 1024L
    const val LIBRE_ANDROID_GB = 20L           // siempre se dejan 20 GB libres para Android

    /** Los 50 GB del servidor, repartidos. Cuando una parte se llena, se borra lo más viejo de esa parte. */
    val CUOTAS_GB = linkedMapOf(
        "respuestas" to 6L, "codigo" to 4L, "agentes" to 10L, "imagenes" to 10L,
        "archivos" to 12L, "modelos" to 6L, "registro" to 1L, "otros" to 1L
    )
}
