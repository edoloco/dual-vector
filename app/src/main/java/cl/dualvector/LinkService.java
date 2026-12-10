package cl.dualvector;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;

import org.json.JSONObject;

/**
 * Servicio en primer plano que mantiene la conexión entre los dos teléfonos (como en DUAL Motion) aunque la
 * pantalla esté en segundo plano. Así el principal puede pedirle al extendido que muestre u oculte la mesa
 * (dvShow / dvHide) y los dos pueden actualizarse juntos (moUpdate). Atiende él mismo el traspaso de imágenes
 * (moImg / moImgReq); lo demás va a la pantalla abierta. En el modo de un solo dispositivo no se arranca.
 */
public final class LinkService extends Service implements Net.Listener {

    static final String CHANNEL = "conexion", CH_ALERT = "avisos";
    private static LinkService inst;
    private static Net.Listener client;
    private static boolean connected;
    private static String info = "";

    private Net net;
    private String role;

    static void start(Context c, String role) {
        Intent i = new Intent(c, LinkService.class).putExtra("role", role);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Exception ignored) { }
    }

    static void stop(Context c) { c.stopService(new Intent(c, LinkService.class)); }

    static void attach(Net.Listener l) {
        client = l;
        if (l != null) l.onState(connected, info);
    }

    static void detach(Net.Listener l) { if (client == l) client = null; }

    static void send(JSONObject m) {
        LinkService s = inst;
        if (s != null && s.net != null) s.net.send(m);
    }

    static boolean isConnected() { return connected; }

    static int queued() { LinkService s = inst; return s != null && s.net != null ? s.net.queued() : 0; }

    static String peer() { LinkService s = inst; return s != null && s.net != null ? s.net.peer() : null; }

    static void connectTo(String ip) { LinkService s = inst; if (s != null && s.net != null) s.net.connectTo(ip); }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        Crash.install(this);
        Images.init(this);
        inst = this;
        channels(this);
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        String r = i != null ? i.getStringExtra("role") : null;
        if (r == null) r = getSharedPreferences("dv", MODE_PRIVATE).getString("role", VectorActivity.EDIT);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_edit)
                .setContentTitle("DUAL Vector")
                .setContentText(VectorActivity.EDIT.equals(r) ? "Mesa de dibujo lista para el principal" : "Conectado con la mesa de dibujo")
                .setContentIntent(PendingIntent.getActivity(this, 1, new Intent(this, VectorActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, 0x10 /* FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE */);
            else startForeground(7, n);
        } catch (Exception e) {
            try { startForeground(7, n); } catch (Exception ignored) { }
        }
        if (net == null || !r.equals(role)) {
            if (net != null) net.stop();
            role = r;
            net = new Net(this, this);
            if (VectorActivity.EDIT.equals(r)) net.startHost();
            else net.startClient(getSharedPreferences("dv", MODE_PRIVATE).getString("ip", null));
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        if (net != null) net.stop();
        net = null;
        connected = false;
        if (inst == this) inst = null;
        super.onDestroy();
    }

    // ---------------------------------------------------------------- mensajes
    @Override public void onState(boolean on, String inf) {
        connected = on;
        info = inf;
        Net.Listener l = client;
        if (l != null) l.onState(on, inf);
    }

    @Override public void onMessage(JSONObject m) {
        switch (m.optString("t")) {
            case "dvShow": if (VectorActivity.EDIT.equals(role)) showStage(m.optBoolean("force")); return;
            case "moUpdate": Updater.fromRemote(this); return;
            case "moImg": Images.onChunk(this, m); return;
            case "moImgReq": Images.onRequest(this, m); return;
            case "dvQuit": if (client == null) { stopSelf(); return; } break;
            default: break;
        }
        Net.Listener l = client;
        if (l != null) l.onMessage(m);
    }

    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    /**
     * Extendido: trae la mesa al frente. Se intenta siempre (en Xiaomi puede bloquearse en silencio aunque haya
     * permiso); si al rato no apareció, queda un aviso que se abre a pantalla completa (o se toca).
     */
    private void showStage(boolean force) {
        if (VectorActivity.visible && !force) return;
        final Intent i = new Intent(this, VectorActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (Settings.canDrawOverlays(this)) {
            ui.post(() -> {
                blip(this);
                ui.postDelayed(() -> { try { startActivity(i); } catch (Exception ignored) { } }, 150);
            });
        } else try { startActivity(i); } catch (Exception ignored) { }
        if (force) main.postDelayed(() -> { if (!VectorActivity.visible) try { startActivity(i); } catch (Exception ignored) { } }, 700);
        main.postDelayed(() -> { if (!VectorActivity.visible) stageNotice(i); }, 1500);
    }

    private void stageNotice(Intent i) {
        channels(this);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        PendingIntent pi = PendingIntent.getActivity(this, 21, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CH_ALERT)
                .setSmallIcon(android.R.drawable.ic_menu_edit)
                .setContentTitle("DUAL Vector")
                .setContentText("Toca para mostrar la mesa de dibujo")
                .setCategory(Notification.CATEGORY_CALL)
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        nm.notify(21, n);
    }

    static void cancelStageNotice(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(21);
    }

    /** Al encender el teléfono: el extendido queda escuchando, para que la mesa aparezca al abrir el principal. */
    public static final class Boot extends android.content.BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            String role = c.getSharedPreferences("dv", MODE_PRIVATE).getString("role", null);
            if (VectorActivity.EDIT.equals(role)) start(c, role);
        }
    }

    static void channels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel a = new NotificationChannel(CHANNEL, "Conexión entre teléfonos", NotificationManager.IMPORTANCE_LOW);
        a.setShowBadge(false);
        nm.createNotificationChannel(a);
        nm.createNotificationChannel(new NotificationChannel(CH_ALERT, "Avisos de DUAL Vector", NotificationManager.IMPORTANCE_HIGH));
    }

    // ---------------------------------------------------------------- abrir desde segundo plano
    private static android.view.View blipView;
    private static final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());

    /** Android 15: con "mostrar sobre otras apps" hace falta una ventana visible un instante (1 px, no se nota). */
    private static void blip(Context c) {
        try {
            android.view.WindowManager wm = (android.view.WindowManager) c.getApplicationContext().getSystemService(Context.WINDOW_SERVICE);
            if (blipView == null) {
                blipView = new android.view.View(c.getApplicationContext());
                blipView.setBackgroundColor(0x01000000);
                android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(1, 1,
                        android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                        android.graphics.PixelFormat.TRANSLUCENT);
                lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
                wm.addView(blipView, lp);
            }
            ui.removeCallbacksAndMessages(wm);
            ui.postAtTime(() -> {
                try { if (blipView != null) wm.removeView(blipView); } catch (Exception ignored) { }
                blipView = null;
            }, wm, android.os.SystemClock.uptimeMillis() + 3000);
        } catch (Exception ignored) { blipView = null; }
    }

    static void startOrNotify(Context c, Intent i, int code, String title, String text) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (!VectorActivity.visible && Settings.canDrawOverlays(c)) {
            ui.post(() -> {
                blip(c);
                ui.postDelayed(() -> { try { c.startActivity(i); } catch (Exception ignored) { } }, 150);
            });
            return;
        }
        if (VectorActivity.visible || Settings.canDrawOverlays(c)) {
            try { c.startActivity(i); return; } catch (Exception ignored) { }
        }
        channels(c);
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        Notification n = new Notification.Builder(c, CH_ALERT)
                .setSmallIcon(android.R.drawable.ic_menu_edit)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(c, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .build();
        nm.notify(code, n);
    }
}
