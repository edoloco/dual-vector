package cl.dualvector;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Archivos de DUAL Vector.
 *
 * Formato propio .dvx: un ZIP igual por dentro al .dmo de DUAL Motion (documento.json + imagenes/), con la marca
 * "DUAL Vector" en dvx.txt. El documento es el MISMO modelo (MDoc): capas, figuras Bézier, símbolos, imágenes y
 * efectos. Por eso pasar un dibujo a DUAL Motion no convierte nada: se escribe un .dmo con lo mismo adentro.
 *
 * Exportar a DUAL Motion (.dmo), como pasaban los dibujos a la animación en los programas de los 2000:
 *   0 capas como capas — cada capa del dibujo es una capa de la animación (con su nombre, color y visibilidad)
 *   1 capas a fotogramas — una sola capa con un fotograma clave por capa (de la de abajo a la de arriba): se
 *     dibuja cada pose en una capa y sale la animación cuadro a cuadro
 *   2 todo en un símbolo — el dibujo entero (con sus capas) queda en un símbolo gráfico y la escena tiene una
 *     instancia: listo para moverlo, escalarlo o interpolarlo
 * También: SVG (para la web u otros programas) y PNG.
 */
final class Files {
    private Files() { }

    static final int REQ_SAVE = 41, REQ_OPEN = 42, REQ_IMAGE = 44, REQ_DMO = 45, REQ_SVG = 46, REQ_PNG = 47;
    static final String DOC_ENTRY = "documento.json";
    private static final Handler main = new Handler(Looper.getMainLooper());

    private static void create(Activity a, String name, String mime, int req) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mime);
        i.putExtra(Intent.EXTRA_TITLE, name);
        try { a.startActivityForResult(i, req); }
        catch (Exception e) { Ui.toast(a, "Este equipo no tiene selector de archivos"); }
    }

    private static void pick(Activity a, String mime, int req) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mime);
        try { a.startActivityForResult(i, req); }
        catch (Exception e) { Ui.toast(a, "Este equipo no tiene selector de archivos"); }
    }

    /** Nombre base del documento (sin extensión). */
    static String base(VectorActivity a) {
        String n = a.prefs().getString("docName", "Dibujo.dvx");
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    static void save(VectorActivity a, boolean as) {
        String uri = a.prefs().getString("docUri", null);
        if (!as && uri != null) { write(a, Uri.parse(uri), true); return; }
        create(a, base(a) + ".dvx", "application/octet-stream", REQ_SAVE);
    }

    static void open(VectorActivity a) { pick(a, "*/*", REQ_OPEN); }
    static void pickImage(VectorActivity a) { pick(a, "image/*", REQ_IMAGE); }

    private static int dmoMode;
    static void exportDmo(VectorActivity a, int mode) { dmoMode = mode; create(a, base(a) + ".dmo", "application/octet-stream", REQ_DMO); }
    static void exportSvg(VectorActivity a) { create(a, base(a) + ".svg", "image/svg+xml", REQ_SVG); }
    static void exportPng(VectorActivity a) { create(a, base(a) + ".png", "image/png", REQ_PNG); }

    static void onResult(VectorActivity a, int req, int res, Intent data) {
        if (res != Activity.RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        if (req == REQ_IMAGE) { a.importImage(u); return; }
        try {
            a.getContentResolver().takePersistableUriPermission(u,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) { }
        switch (req) {
            case REQ_SAVE: write(a, u, false); break;
            case REQ_OPEN: openUri(a, u); break;
            case REQ_DMO: background(a, "Exportado para DUAL Motion", () -> writeDmo(a, u, dmoMode)); break;
            case REQ_SVG: { final String svg = Svg.of(a.doc()); background(a, "SVG exportado", () -> text(a, u, svg)); break; }
            case REQ_PNG: { final Bitmap b = render(a.doc(), 2); background(a, "PNG exportado", () -> png(a, u, b)); break; }
            default: break;
        }
    }

    interface Job { void run() throws Exception; }

    private static void background(VectorActivity a, String ok, Job j) {
        new Thread(() -> {
            String err = null;
            try { j.run(); } catch (Throwable e) { err = e.getMessage() == null ? e.toString() : e.getMessage(); }
            final String fe = err;
            main.post(() -> Ui.toast(a, fe == null ? ok : "No se pudo: " + fe));
        }, "dv-archivo").start();
    }

    // ================================================================ .dvx propio
    private static void write(VectorActivity a, Uri u, boolean quiet) {
        final String json = a.doc().toJson().toString();
        final java.util.List<String[]> parts = parts(a, a.doc());
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            boolean ok;
            try { zip(app, u, "dvx.txt", "DUAL Vector\nformato 1\n", json, parts); ok = true; } catch (Throwable e) { ok = false; }
            final boolean r = ok;
            main.post(() -> {
                if (r) {
                    a.prefs().edit().putString("docUri", u.toString()).putString("docName", displayName(a, u)).apply();
                    a.savedToFile();
                    Ui.toast(a, "Guardado: " + displayName(a, u));
                } else if (quiet) save(a, true);
                else Ui.toast(a, "No se pudo guardar");
            });
        }, "dv-guardar").start();
    }

    /** Las imágenes de la biblioteca que van dentro del archivo: {nombre en el zip, ruta}. */
    private static java.util.List<String[]> parts(Context c, MDoc d) {
        java.util.ArrayList<String[]> l = new java.util.ArrayList<>();
        for (MDoc.Image im : d.images) {
            java.io.File f = Images.file(c, im.id, im.ext);
            if (f.isFile()) l.add(new String[]{"imagenes/" + im.id + "." + im.ext, f.getPath()});
        }
        return l;
    }

    private static synchronized void zip(Context c, Uri u, String markName, String mark, String json,
                                         java.util.List<String[]> parts) throws Exception {
        OutputStream os;
        try { os = c.getContentResolver().openOutputStream(u, "wt"); }
        catch (Exception e) { os = c.getContentResolver().openOutputStream(u, "w"); }
        if (os == null) throw new Exception("sin salida");
        try (ZipOutputStream z = new ZipOutputStream(new java.io.BufferedOutputStream(os, 1 << 16))) {
            z.putNextEntry(new ZipEntry(markName));
            z.write(mark.getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            z.putNextEntry(new ZipEntry(DOC_ENTRY));
            z.write(json.getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            byte[] buf = new byte[65536];
            for (String[] p : parts) {
                z.putNextEntry(new ZipEntry(p[0]));
                try (InputStream in = new java.io.FileInputStream(p[1])) {
                    int n;
                    while ((n = in.read(buf)) > 0) z.write(buf, 0, n);
                }
                z.closeEntry();
            }
        }
    }

    /** Abre un .dvx propio o un .dmo de DUAL Motion (de una animación se toma el primer fotograma de cada capa). */
    private static void openUri(VectorActivity a, Uri u) {
        Ui.toast(a, "Abriendo…");
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            MDoc d = read(app, u);
            main.post(() -> {
                if (a.isFinishing()) return;
                if (d == null) { Ui.toast(a, "No se pudo abrir: no es un archivo de DUAL Vector ni de DUAL Motion"); return; }
                a.prefs().edit().putString("docUri", u.toString()).putString("docName", displayName(a, u)).apply();
                if (displayName(a, u).toLowerCase().endsWith(".dmo")) a.prefs().edit().remove("docUri").apply(); // no se pisa la animación
                a.loadDoc(d);
                Ui.toast(a, "Abierto: " + displayName(a, u));
            });
        }, "dv-abrir").start();
    }

    static MDoc read(Context a, Uri u) {
        try (InputStream raw = a.getContentResolver().openInputStream(u)) {
            if (raw == null) return null;
            java.io.BufferedInputStream in = new java.io.BufferedInputStream(raw, 1 << 16);
            in.mark(4);
            int first = in.read();
            in.reset();
            if (first == '{') return parse(in);
            MDoc doc = null;
            try (ZipInputStream z = new ZipInputStream(in)) {
                ZipEntry e;
                while ((e = z.getNextEntry()) != null) {
                    String nm = e.getName();
                    if (DOC_ENTRY.equals(nm)) doc = parse(new java.io.FilterInputStream(z) { @Override public void close() { } });
                    else if (nm.startsWith("imagenes/") && nm.substring(9).matches("[a-z0-9]+\\.(png|jpg)")) {
                        java.io.File f = new java.io.File(Images.dir(a), nm.substring(9));
                        if (!f.isFile()) copyTo(z, f);
                    }
                }
            }
            return doc;
        } catch (Throwable ignored) { }
        return null;
    }

    private static MDoc parse(InputStream in) throws Exception {
        MDoc d = new MDoc();
        d.loadStream(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        return d;
    }

    private static void copyTo(InputStream in, java.io.File f) throws java.io.IOException {
        java.io.File tmp = new java.io.File(f.getPath() + ".tmp");
        try (OutputStream o = new java.io.FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(f);
    }

    static String displayName(Context a, Uri u) {
        try (Cursor c = a.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String s = c.getString(0);
                if (s != null) return s;
            }
        } catch (Exception ignored) { }
        String s = u.getLastPathSegment();
        return s == null ? "Dibujo.dvx" : s;
    }

    // ================================================================ exportar a DUAL Motion
    private static void writeDmo(VectorActivity a, Uri u, int mode) throws Exception {
        JSONObject d = forMotion(a.doc().toJson(), mode, base(a));
        zip(a.getApplicationContext(), u, "dmo.txt", "DUAL Motion\nformato 1\n", d.toString(), parts(a, a.doc()));
    }

    /**
     * El documento tal como lo abre DUAL Motion. Es el mismo JSON (mismas figuras, símbolos, imágenes y efectos);
     * solo cambia cómo se reparten las capas según el modo.
     */
    static JSONObject forMotion(JSONObject src, int mode, String name) throws JSONException {
        JSONObject d = new JSONObject(src.toString());
        d.put("scene", "Escena 1");
        JSONArray layers = d.optJSONArray("layers");
        if (layers == null) layers = new JSONArray();
        if (mode == 1) { // capas a fotogramas: la de abajo es el fotograma 1
            JSONArray keys = new JSONArray();
            int f = 0;
            for (int i = layers.length() - 1; i >= 0; i--) {
                JSONObject L = layers.getJSONObject(i);
                if (!L.optBoolean("vis", true)) continue; // las capas ocultas (guías, bocetos) no van
                JSONObject k = firstKey(L);
                if (k == null) continue;
                k.put("f", f++);
                keys.put(k);
            }
            if (keys.length() == 0) keys.put(new JSONObject().put("f", 0).put("s", new JSONArray()));
            JSONObject L = new JSONObject();
            L.put("name", name); L.put("vis", true); L.put("lock", false); L.put("out", false);
            L.put("color", 0xFF2FA866); L.put("len", Math.max(1, f));
            L.put("keys", keys);
            d.put("layers", new JSONArray().put(L));
            d.put("seq", 2);
        } else if (mode == 2) { // todo en un símbolo gráfico, con una instancia en el centro de la página
            JSONArray syms = d.optJSONArray("symbols");
            if (syms == null) syms = new JSONArray();
            int seq = d.optInt("symSeq", 1);
            String id = "dv" + Long.toString(System.currentTimeMillis(), 36);
            float cx = d.optInt("w", 1280) / 2f, cy = d.optInt("h", 720) / 2f;
            // el punto de registro del símbolo queda en su centro (la página se corre al origen)
            JSONArray inner = new JSONArray();
            for (int i = 0; i < layers.length(); i++) inner.put(shifted(layers.getJSONObject(i), -cx, -cy));
            JSONObject S = new JSONObject();
            S.put("id", id); S.put("name", name); S.put("layers", inner);
            syms.put(S);
            d.put("symbols", syms);
            d.put("symSeq", seq + 1);
            JSONObject inst = new JSONObject();
            inst.put("n", new JSONArray().put(cx).put(cy).put(cx).put(cy).put(cx).put(cy));
            inst.put("y", id); inst.put("lp", 2); inst.put("w", 1);
            JSONObject k = new JSONObject().put("f", 0).put("s", new JSONArray().put(inst));
            JSONObject L = new JSONObject();
            L.put("name", name); L.put("vis", true); L.put("lock", false); L.put("out", false);
            L.put("color", 0xFF2FA866); L.put("len", 1);
            L.put("keys", new JSONArray().put(k));
            d.put("layers", new JSONArray().put(L));
            d.put("seq", 2);
        } else { // capas como capas: un solo fotograma de largo cada una
            for (int i = 0; i < layers.length(); i++) layers.getJSONObject(i).put("len", 1);
        }
        return d;
    }

    private static JSONObject firstKey(JSONObject L) throws JSONException {
        JSONArray ks = L.optJSONArray("keys");
        if (ks == null || ks.length() == 0) return null;
        return new JSONObject(ks.getJSONObject(0).toString());
    }

    /** Copia de una capa con todas sus figuras corridas (dx, dy). Instancias e imágenes también: todo es n[]. */
    private static JSONObject shifted(JSONObject L, float dx, float dy) throws JSONException {
        JSONObject c = new JSONObject(L.toString());
        JSONArray ks = c.optJSONArray("keys");
        for (int i = 0; ks != null && i < ks.length(); i++) {
            JSONObject k = ks.getJSONObject(i);
            // la pose de la capa (si se usó Transformación libre) gira alrededor de px, py: también se corre
            if (k.has("px")) k.put("px", k.optDouble("px") + dx);
            if (k.has("py")) k.put("py", k.optDouble("py") + dy);
            JSONArray ss = k.optJSONArray("s");
            for (int j = 0; ss != null && j < ss.length(); j++) {
                JSONArray n = ss.getJSONObject(j).optJSONArray("n");
                for (int q = 0; n != null && q + 1 < n.length(); q += 2) {
                    n.put(q, Math.round((n.optDouble(q) + dx) * 100) / 100.0);
                    n.put(q + 1, Math.round((n.optDouble(q + 1) + dy) * 100) / 100.0);
                }
            }
        }
        return c;
    }

    // ================================================================ SVG y PNG
    private static void text(Context c, Uri u, String s) throws Exception {
        try (OutputStream o = c.getContentResolver().openOutputStream(u, "wt")) {
            if (o == null) throw new Exception("sin salida");
            o.write(s.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** La página dibujada en un Bitmap (escala k), con fondo blanco. */
    static Bitmap render(MDoc d, float k) {
        int w = Math.max(1, Math.round(d.w * k)), h = Math.max(1, Math.round(d.h * k));
        while ((long) w * h > 16_000_000L) { k *= 0.8f; w = Math.round(d.w * k); h = Math.round(d.h * k); }
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(0xFFFFFFFF);
        c.scale(k, k);
        Render.frame(c, d, 0, true, false, 1f / k);
        return b;
    }

    private static void png(Context c, Uri u, Bitmap b) throws Exception {
        try (OutputStream o = c.getContentResolver().openOutputStream(u, "wt")) {
            if (o == null) throw new Exception("sin salida");
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
        } finally { b.recycle(); }
    }
}
