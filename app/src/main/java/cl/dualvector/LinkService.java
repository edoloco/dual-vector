package cl.dualvector;

import android.content.Context;
import android.content.Intent;

import org.json.JSONObject;

/**
 * Conexión entre teléfonos: en esta primera versión DUAL Vector trabaja en UN dispositivo (teléfono o tableta,
 * con mouse o lápiz). Esta clase deja las mismas llamadas que en DUAL Motion (Images, Updater) para sumar más
 * adelante el modo de dos teléfonos sin tocar esas clases.
 */
final class LinkService {
    private LinkService() { }

    static boolean isConnected() { return false; }

    static int queued() { return 0; }

    static void send(JSONObject m) { /* un solo dispositivo: no hay a quién mandar */ }

    /** Abre la pantalla pedida (aquí la app está a la vista, así que basta con abrirla). */
    static void startOrNotify(Context c, Intent i, int id, String title, String text) {
        try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
    }
}
