package ar.iara.servidor

/** Lo que el servidor está haciendo ahora. Lo leen la pantalla y el latido. */
object Estado {
    @Volatile var modo = "iniciando"          // activo | parado | pausado_calor | pausado_bateria | sin_internet | iniciando
    @Volatile var motivo = ""
    @Volatile var paradoManual = false
    @Volatile var ultimoLatido = 0L
    @Volatile var errorLatido = ""
    @Volatile var inicio = System.currentTimeMillis()
    @Volatile var bateria = 0
    @Volatile var cargando = false
    @Volatile var temperatura = 0.0
    @Volatile var wifi = false
    @Volatile var internet = false
    @Volatile var ramLibreMb = 0L
    @Volatile var ramTotalMb = 0L
    @Volatile var agentesCorriendo = 0
    @Volatile var agentesEsperando = 0
    @Volatile var agenteTipo = ""
    @Volatile var agenteDesde = 0L
    @Volatile var agentePasos = 0
    @Volatile var hayActualizacion: String? = null      // versionName nueva, si hay
    @Volatile var urlActualizacion: String? = null

    fun textoModo(): String = when (modo) {
        "activo" -> "🟢 Activo"
        "parado" -> "🛑 Parado (parada total)"
        "pausado_calor" -> "🌡️ En pausa: el celu está muy caliente"
        "pausado_bateria" -> "🔋 En pausa: batería baja y desenchufado"
        "sin_internet" -> "📡 Sin internet"
        else -> "⏳ Iniciando…"
    }
}
