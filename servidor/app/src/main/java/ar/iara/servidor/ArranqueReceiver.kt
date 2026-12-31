package ar.iara.servidor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Cuando el celu se prende (o se actualiza la app), el servidor arranca solo. */
class ArranqueReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (Cripto.leer(ctx, "cuenta_refresh") != null) ServicioIara.iniciar(ctx)
    }
}
