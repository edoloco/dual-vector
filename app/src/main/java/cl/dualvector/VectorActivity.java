package cl.dualvector;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * DUAL Vector: dibujo vectorial (ilustración) para Android, en un teléfono o una tableta, con dedos, mouse o
 * lápiz. El documento es el mismo de DUAL Motion (MDoc): lo dibujado aquí se abre allá tal cual.
 *
 * Pantalla: encabezado (archivo, deshacer, zoom, exportar), herramientas a la izquierda, la mesa (StageView) al
 * centro y el panel a la derecha (o abajo con el equipo parado): color, inspector, alinear, trazados, capas y
 * página. Abajo una barra de estado con la posición del puntero.
 */
public final class VectorActivity extends Activity implements StageView.Host {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private MDoc doc = new MDoc();
    private final State st = new State();
    private SharedPreferences prefs;
    private StageView stage;
    private LinearLayout side;
    private TextView title, statusT;
    private Ui.ToolButton[] tools;
    private boolean space;
    private float hx = Float.NaN, hy = Float.NaN;
    private int selN;
    private boolean fileDirty;
    /** Qué pinta la paleta: false = relleno, true = trazo. */
    private boolean palStroke;

    static final int[] PALETTE = {0xFF000000, 0xFF555555, 0xFFAAAAAA, 0xFFFFFFFF, 0xFFE53935, 0xFFF57C1F,
            0xFFFDD835, 0xFF2FA866, 0xFF00897B, 0xFF29B6F6, 0xFF2F7BE0, 0xFF5E35B1, 0xFFC2185B, 0xFF8D6E63};

    // ================================================================ ciclo de vida
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Crash.install(this);
        Images.init(this);
        prefs = getSharedPreferences("dv", MODE_PRIVATE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        st.tool = prefs.getInt("tool", State.PEN);
        st.stroke = prefs.getInt("sc", 0xFF000000);
        st.fill = prefs.getInt("fc", 0xFFF57C1F);
        st.width = prefs.getFloat("sw", 2);
        restore();
        buildUi();
        Crash.showIfAny(this);
        Updater.checkQuiet(this);
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        buildUi(); // de lado: panel a la derecha; parado: panel abajo
    }

    @Override protected void onPause() {
        super.onPause();
        saveLocal();
        prefs.edit().putInt("tool", st.tool).putInt("sc", st.stroke).putInt("fc", st.fill).putFloat("sw", st.width).apply();
    }

    @Override protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        Files.onResult(this, req, res, data);
    }

    SharedPreferences prefs() { return prefs; }

    // ================================================================ guardado de recuperación
    private File localFile() { return new File(getFilesDir(), "actual.json"); }

    private void restore() {
        File f = localFile();
        if (!f.isFile()) return;
        try (java.io.Reader r = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(f), StandardCharsets.UTF_8))) {
            MDoc d = new MDoc();
            d.loadStream(r);
            doc = d;
            Images.need(this, doc);
        } catch (Exception ignored) { }
    }

    private final Runnable saveR = this::saveLocal;

    private void saveLocal() {
        ui.removeCallbacks(saveR);
        final String json = doc.toJson().toString();
        final File f = localFile();
        new Thread(() -> {
            File tmp = new File(f.getPath() + ".tmp");
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(tmp)) {
                o.write(json.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) { return; }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(f);
        }, "dv-recuperacion").start();
    }

    void savedToFile() { fileDirty = false; refreshTitle(); }

    /** Lo abierto desde un archivo pasa a ser el documento (se puede deshacer). */
    void loadDoc(MDoc d) {
        doc.replaceWith(d);
        st.toScene();
        st.layer = 0;
        st.frame = 0;
        Images.need(this, doc);
        fileDirty = false;
        if (stage != null) { stage.clearSel(); stage.fit(); }
        refreshAll();
        saveLocal();
    }

    // ================================================================ armar la pantalla
    private int dp(float v) { return Ui.dp(this, v); }

    private void buildUi() {
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.WORK);

        root.addView(header(), new LinearLayout.LayoutParams(-1, dp(48)));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        View toolStrip = toolStrip(land);
        if (stage == null) stage = new StageView(this, this);
        else if (stage.getParent() != null) ((ViewGroup) stage.getParent()).removeView(stage);
        stage.setFocusable(true);

        ScrollView sideScroll = new ScrollView(this);
        side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setPadding(dp(10), dp(8), dp(10), dp(16));
        sideScroll.addView(side);
        Ui.panel(sideScroll, Ui.glass(this));

        if (land) {
            body.addView(toolStrip, new LinearLayout.LayoutParams(dp(58), -1));
            body.addView(stage, new LinearLayout.LayoutParams(0, -1, 1));
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(290), -1);
            sp.setMargins(dp(4), dp(4), dp(4), dp(4));
            body.addView(sideScroll, sp);
        } else {
            body.addView(stage, new LinearLayout.LayoutParams(-1, 0, 6));
            body.addView(toolStrip, new LinearLayout.LayoutParams(-1, dp(52)));
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, 0, 4);
            sp.setMargins(dp(4), dp(4), dp(4), dp(4));
            body.addView(sideScroll, sp);
        }

        statusT = Ui.label(this, "", 12, 0xFFFFFFFF);
        statusT.setPadding(dp(12), 0, dp(12), 0);
        statusT.setGravity(Gravity.CENTER_VERTICAL);
        statusT.setBackgroundColor(0xFF37474F);
        root.addView(statusT, new LinearLayout.LayoutParams(-1, dp(24)));

        setContentView(root);
        refreshAll();
    }

    private View header() {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(8), dp(4), dp(8), dp(4));
        h.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFFFF9440, 0xFFF06A10}));
        title = Ui.label(this, "DUAL Vector", 15, 0xFFFFFFFF);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setOnClickListener(v -> menu());
        h.addView(title, new LinearLayout.LayoutParams(0, -1, 1));
        title.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout btns = new LinearLayout(this);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(btns);
        h.addView(hs, new LinearLayout.LayoutParams(-2, -1));
        head(btns, "☰", "Menú", this::menu);
        head(btns, "📂", "Abrir (Ctrl+O)", () -> Files.open(this));
        head(btns, "💾", "Guardar (Ctrl+S)", () -> Files.save(this, false));
        head(btns, "↶", "Deshacer (Ctrl+Z)", () -> doOp("undo"));
        head(btns, "↷", "Rehacer (Ctrl+Y)", () -> doOp("redo"));
        head(btns, "－", "Alejar (Ctrl+−)", () -> stage.zoomBy(1 / 1.25f));
        head(btns, "＋", "Acercar (Ctrl++)", () -> stage.zoomBy(1.25f));
        head(btns, "⤢", "Ver toda la página (Ctrl+0)", () -> stage.fit());
        TextView ex = Ui.sym(this, "→ DUAL Motion", "Exportar a DUAL Motion (Ctrl+E)", this::exportMotion);
        ex.setTextSize(13);
        ex.setTextColor(0xFFFFFFFF);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Ui.GREEN);
        g.setCornerRadius(dp(10));
        ex.setBackground(g);
        ex.setPadding(dp(10), 0, dp(10), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(36));
        lp.setMargins(dp(6), 0, 0, 0);
        btns.addView(ex, lp);
        return h;
    }

    private void head(LinearLayout row, String s, String name, Runnable r) {
        TextView t = Ui.sym(this, s, name, r);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(17);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(40), dp(36));
        lp.setMargins(dp(3), 0, 0, 0);
        row.addView(t, lp);
    }

    /** Las herramientas en el orden de un programa de ilustración (sin la Mano: se usa con dos dedos o espacio). */
    private static final int[] TOOL_ORDER = {State.SEL, State.SUB, State.FREE, State.PEN, State.PENCIL, State.LINE,
            State.RECT, State.OVAL, State.BRUSH, State.BUCKET, State.INK, State.DROPPER, State.ERASER, State.HAND};

    private View toolStrip(boolean vertical) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER);
        l.setPadding(dp(4), dp(4), dp(4), dp(4));
        tools = new Ui.ToolButton[State.TOOLS];
        for (int t : TOOL_ORDER) {
            Ui.ToolButton tb = new Ui.ToolButton(this, t);
            tb.setOnClickListener(v -> setTool(t));
            tools[t] = tb;
            l.addView(tb, new LinearLayout.LayoutParams(dp(46), dp(46)));
        }
        FrameLayout wrap = new FrameLayout(this);
        View sc;
        if (vertical) { ScrollView s = new ScrollView(this); s.addView(l); sc = s; }
        else { HorizontalScrollView s = new HorizontalScrollView(this); s.addView(l); sc = s; }
        wrap.addView(sc);
        Ui.panel(wrap, Ui.orange(this));
        return wrap;
    }

    // ================================================================ panel
    private void refreshAll() {
        if (stage == null) return;
        for (int i = 0; tools != null && i < tools.length; i++) if (tools[i] != null) tools[i].setOn(i == st.tool);
        refreshTitle();
        buildSide();
        refreshStatus();
        stage.invalidate();
    }

    private void refreshTitle() {
        if (title == null) return;
        String n = prefs.getString("docUri", null) == null ? "Sin guardar" : prefs.getString("docName", "Dibujo.dvx");
        title.setText("DUAL Vector · " + n + (fileDirty ? " •" : ""));
    }

    private void refreshStatus() {
        if (statusT == null) return;
        StringBuilder s = new StringBuilder(State.NAMES[st.tool]);
        MDoc.Layer L = lay(st.layer);
        if (L != null) s.append("  ·  ").append(L.name);
        if (!Float.isNaN(hx)) s.append(String.format(Locale.US, "  ·  x %.1f  y %.1f", hx, hy));
        if (selN > 0) s.append("  ·  ").append(selN).append(selN == 1 ? " elegido" : " elegidos");
        s.append("  ·  página ").append(doc.w).append(" × ").append(doc.h);
        statusT.setText(s);
    }

    private MDoc.Layer lay(int i) {
        java.util.List<MDoc.Layer> T = doc.timeline(st.sym);
        return i >= 0 && i < T.size() ? T.get(i) : null;
    }

    private void section(String name) {
        TextView t = Ui.label(this, name, 13, Ui.GREEN);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(10), 0, dp(4));
        side.addView(t);
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        side.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return r;
    }

    private TextView btn(LinearLayout row, String s, String name, Runnable r) {
        TextView t = Ui.sym(this, s, name, r);
        t.setTextSize(s.length() > 2 ? 12 : 16);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        row.addView(t, lp);
        return t;
    }

    private EditText num(LinearLayout row, String label, float v) {
        row.addView(Ui.label(this, label, 12, Ui.INK));
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setTextSize(13);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        e.setText(Float.isNaN(v) ? "" : fmt(v));
        e.setSelectAllOnFocus(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(dp(2), 0, dp(6), 0);
        row.addView(e, lp);
        return e;
    }

    private static String fmt(float v) {
        float r = Math.round(v * 10) / 10f;
        return r == (long) r ? Long.toString((long) r) : String.format(Locale.US, "%.1f", r);
    }

    private static float parse(EditText e) {
        try { return Float.parseFloat(e.getText().toString().trim().replace(',', '.')); }
        catch (Exception x) { return Float.NaN; }
    }

    private void buildSide() {
        if (side == null) return;
        View f = getCurrentFocus();
        if (f instanceof EditText && side.findFocus() == f) return; // no se rehace mientras se escribe un número
        side.removeAllViews();
        colorSection();
        toolOptions();
        inspector();
        layersSection();
        pageSection();
    }

    // ---------------------------------------------------------------- color
    private void colorSection() {
        section("Trazo y relleno");
        LinearLayout r = row();
        r.addView(swatch(st.stroke, true), new LinearLayout.LayoutParams(dp(54), dp(40)));
        r.addView(Ui.label(this, " Trazo   ", 12, Ui.INK));
        r.addView(swatch(st.fill, false), new LinearLayout.LayoutParams(dp(54), dp(40)));
        r.addView(Ui.label(this, " Relleno", 12, Ui.INK));
        LinearLayout w = row();
        w.addView(Ui.label(this, "Grosor " + fmt(st.width) + "  ", 12, Ui.INK));
        btn(w, "−", "Más delgado", () -> setWidth(st.width <= 1 ? Math.max(0.25f, st.width - 0.25f) : st.width - 1));
        btn(w, "＋", "Más grueso", () -> setWidth(st.width < 1 ? st.width + 0.25f : st.width + 1));
        btn(w, "⇄", "Cambiar trazo y relleno", () -> {
            int a = st.stroke; st.stroke = st.fill; st.fill = a;
            stage.styleSelection("s"); stage.styleSelection("f");
            refreshAll();
        });
        LinearLayout tg = row();
        TextView a = btn(tg, palStroke ? "Paleta → ● Trazo" : "Paleta → ● Relleno", "Qué pinta la paleta", () -> { palStroke = !palStroke; buildSide(); });
        a.setTextSize(12);
        for (int k = 0; k < 2; k++) {
            LinearLayout pr = row();
            for (int i = k * 7; i < k * 7 + 7; i++) {
                final int c = PALETTE[i];
                View v = new View(this);
                GradientDrawable g = new GradientDrawable();
                g.setColor(c);
                g.setCornerRadius(dp(6));
                g.setStroke(dp(1), 0x55000000);
                v.setBackground(g);
                v.setOnClickListener(x -> setColor(palStroke, c));
                v.setOnLongClickListener(x -> { setColor(!palStroke, c); return true; });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(28), 1);
                lp.setMargins(dp(2), dp(2), dp(2), dp(2));
                pr.addView(v, lp);
            }
        }
        LinearLayout nr = row();
        btn(nr, "Sin trazo", "Quitar el trazo", () -> setColor(true, 0));
        btn(nr, "Sin relleno", "Quitar el relleno", () -> setColor(false, 0));
    }

    private View swatch(int color, boolean stroke) {
        View v = new View(this) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                float w = getWidth(), h = getHeight(), r = dp(6);
                // tablero de fondo (para ver la transparencia y "sin color")
                p.setColor(0xFFFFFFFF); c.drawRoundRect(0, 0, w, h, r, r, p);
                p.setColor(0xFFDDDDDD);
                for (int y = 0; y < h; y += dp(6)) for (int x = (y / dp(6)) % 2 * dp(6); x < w; x += dp(12)) c.drawRect(x, y, x + dp(6), y + dp(6), p);
                if (color == 0) { p.setColor(Ui.RED); p.setStrokeWidth(dp(2)); c.drawLine(0, h, w, 0, p); }
                else if (stroke) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(dp(7)); p.setColor(color); c.drawRoundRect(dp(4), dp(4), w - dp(4), h - dp(4), r, r, p); p.setStyle(Paint.Style.FILL); }
                else { p.setColor(color); c.drawRoundRect(0, 0, w, h, r, r, p); }
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(dp(1)); p.setColor(0x88000000);
                c.drawRoundRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, r, r, p); p.setStyle(Paint.Style.FILL);
            }
        };
        v.setOnClickListener(x -> openMixer(stroke));
        v.setContentDescription(stroke ? "Color del trazo" : "Color del relleno");
        return v;
    }

    private void openMixer(boolean stroke) {
        final ColorMixer mx = new ColorMixer(this, stroke ? st.stroke : st.fill);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        box.addView(mx, new LinearLayout.LayoutParams(dp(330), dp(150)));
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(Ui.label(this, "#", 16, Ui.INK));
        final EditText hex = new EditText(this);
        hex.setSingleLine(true);
        hex.setText(String.format("%08X", mx.color()));
        r.addView(hex, new LinearLayout.LayoutParams(dp(130), -2));
        box.addView(r);
        mx.onChange = c -> { if (!hex.hasFocus()) hex.setText(String.format("%08X", c)); };
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle(stroke ? "Color del trazo" : "Color del relleno").setView(box)
                .setNegativeButton("Cancelar", null)
                .setNeutralButton("Sin color", (d, w) -> setColor(stroke, 0))
                .setPositiveButton("Listo", (d, w) -> {
                    int c = mx.color();
                    if (hex.hasFocus()) try {
                        String s = hex.getText().toString().trim().replace("#", "");
                        long v = Long.parseLong(s, 16);
                        c = s.length() <= 6 ? (int) (0xFF000000L | v) : (int) v;
                    } catch (Exception ignored) { }
                    setColor(stroke, c);
                }).show();
    }

    private void setColor(boolean stroke, int c) {
        if (stroke) st.stroke = c; else st.fill = c;
        stage.styleSelection(stroke ? "s" : "f");
        refreshAll();
    }

    private void setWidth(float w) {
        st.width = Math.max(0.25f, Math.min(200, w));
        stage.styleSelection("w");
        refreshAll();
    }

    // ---------------------------------------------------------------- opciones de la herramienta
    private void toolOptions() {
        if (st.tool == State.BUCKET) {
            section("Cubo de pintura");
            LinearLayout r = row();
            r.addView(Ui.label(this, "Tolerancia " + st.tol + "  ", 12, Ui.INK));
            btn(r, "−", "Menos", () -> { st.tol = Math.max(0, st.tol - 10); buildSide(); });
            btn(r, "＋", "Más", () -> { st.tol = Math.min(120, st.tol + 10); buildSide(); });
            LinearLayout g = row();
            g.addView(Ui.label(this, "Cerrar huecos " + st.gap + "  ", 12, Ui.INK));
            btn(g, "−", "Menos", () -> { st.gap = Math.max(0, st.gap - 1); buildSide(); });
            btn(g, "＋", "Más", () -> { st.gap = Math.min(20, st.gap + 1); buildSide(); });
            LinearLayout a = row();
            btn(a, st.fillAll ? "● Mira todas las capas" : "○ Solo esta capa", "Qué capas mira el cubo", () -> { st.fillAll = !st.fillAll; buildSide(); });
        } else if (st.tool == State.BRUSH) {
            section("Pincel");
            String[] m = {"Normal", "Pintar rellenos", "Pintar detrás", "Pintar dentro"};
            LinearLayout r = row();
            for (int i = 0; i < m.length; i++) { final int k = i; btn(r, (st.brushMode == i ? "● " : "") + m[i], m[i], () -> { st.brushMode = k; buildSide(); }); }
        } else if (st.tool == State.ERASER) {
            section("Borrador");
            String[] m = {"Normal", "Solo rellenos", "Solo líneas", "Figura entera"};
            LinearLayout r = row();
            for (int i = 0; i < m.length; i++) { final int k = i; btn(r, (st.eraseMode == i ? "● " : "") + m[i], m[i], () -> { st.eraseMode = k; buildSide(); }); }
        }
    }

    // ---------------------------------------------------------------- inspector de objeto
    private void inspector() {
        section(selN > 0 ? "Objeto (" + selN + ")" : "Objeto");
        RectF b = new RectF();
        boolean has = stage.selectionBounds(b);
        if (!has) {
            TextView t = Ui.label(this, "Elige algo con la flecha (V) para ver y cambiar su posición, tamaño, giro y alineación.", 12, 0xFF607D8B);
            side.addView(t);
            return;
        }
        LinearLayout r1 = row();
        final EditText ex = num(r1, "X", b.left), ey = num(r1, "Y", b.top);
        LinearLayout r2 = row();
        final EditText ew = num(r2, "An", b.width()), eh = num(r2, "Al", b.height());
        LinearLayout r3 = row();
        final boolean[] lock = {prefs.getBoolean("propLock", true)};
        btn(r3, lock[0] ? "🔗 Proporción" : "⛓ Libre", "Mantener la proporción al cambiar ancho o alto", () -> {
            prefs.edit().putBoolean("propLock", !lock[0]).apply();
            buildSide();
        });
        btn(r3, "Aplicar", "Aplicar posición y tamaño", () -> {
            float w = parse(ew), h = parse(eh);
            if (lock[0] && b.width() > 0 && b.height() > 0) {
                boolean wChanged = !Float.isNaN(w) && Math.abs(w - b.width()) > 0.05f;
                boolean hChanged = !Float.isNaN(h) && Math.abs(h - b.height()) > 0.05f;
                if (wChanged && !hChanged) h = w * b.height() / b.width();
                else if (hChanged && !wChanged) w = h * b.width() / b.height();
            }
            stage.setSelectionBox(parse(ex), parse(ey), w, h);
            hideKeyboard();
        });
        LinearLayout r4 = row();
        final EditText er = num(r4, "Giro°", 0);
        btn(r4, "⟳", "Girar lo elegido", () -> { float v = parse(er); if (!Float.isNaN(v) && v != 0) stage.rotateSelection(v); hideKeyboard(); });
        btn(r4, "⇋", "Voltear horizontal", () -> stage.flipSelection(true));
        btn(r4, "⇵", "Voltear vertical", () -> stage.flipSelection(false));

        section("Alinear" + (selN == 1 ? " (a la página)" : ""));
        LinearLayout a1 = row();
        btn(a1, "⇤", "Alinear a la izquierda", () -> stage.align(0));
        btn(a1, "↔", "Centrar a lo ancho", () -> stage.align(1));
        btn(a1, "⇥", "Alinear a la derecha", () -> stage.align(2));
        btn(a1, "⤒", "Alinear arriba", () -> stage.align(3));
        btn(a1, "↕", "Centrar a lo alto", () -> stage.align(4));
        btn(a1, "⤓", "Alinear abajo", () -> stage.align(5));
        LinearLayout a2 = row();
        btn(a2, "Repartir ↔", "Repartir a lo ancho (3 o más)", () -> stage.align(6));
        btn(a2, "Repartir ↕", "Repartir a lo alto (3 o más)", () -> stage.align(7));

        section("Trazados");
        LinearLayout p1 = row();
        btn(p1, "Unir", "Unir las figuras en una", () -> stage.pathOp(0));
        btn(p1, "Intersecar", "Dejar solo lo que comparten", () -> stage.pathOp(1));
        LinearLayout p2 = row();
        btn(p2, "Perforar", "La de arriba recorta a las de abajo", () -> stage.pathOp(2));
        btn(p2, "Dividir", "Partir las figuras donde se cruzan", () -> stage.pathOp(3));

        section("Orden y grupos");
        LinearLayout o1 = row();
        btn(o1, "Al frente", "Traer al frente (Ctrl+])", () -> stage.orderSelection(true));
        btn(o1, "Atrás", "Enviar atrás (Ctrl+[)", () -> stage.orderSelection(false));
        LinearLayout o2 = row();
        btn(o2, "Agrupar", "Agrupar como símbolo (Ctrl+G)", () -> stage.convertToSymbol());
        btn(o2, "Desagrupar", "Separar el grupo (Ctrl+Mayús+G)", () -> stage.breakApart());
        btn(o2, "Editar", "Editar el grupo por dentro", () -> stage.editSelectedSymbol());
    }

    private void hideKeyboard() {
        View f = getCurrentFocus();
        if (f == null) return;
        f.clearFocus();
        android.view.inputmethod.InputMethodManager im = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(f.getWindowToken(), 0);
        stage.requestFocus();
        refreshAll();
    }

    // ---------------------------------------------------------------- capas
    private void layersSection() {
        section(st.inSymbol() ? "Capas del grupo" : "Capas");
        java.util.List<MDoc.Layer> T = doc.timeline(st.sym);
        for (int i = 0; i < T.size(); i++) {
            final int li = i;
            MDoc.Layer L = T.get(i);
            if (L.audio) continue;
            LinearLayout r = row();
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(i == st.layer ? 0x332FA866 : 0x00000000);
            bg.setCornerRadius(dp(8));
            r.setBackground(bg);
            View dot = new View(this);
            GradientDrawable dg = new GradientDrawable();
            dg.setColor(L.color);
            dg.setCornerRadius(dp(5));
            dot.setBackground(dg);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(10), dp(10));
            dl.setMargins(dp(6), 0, dp(6), 0);
            r.addView(dot, dl);
            TextView name = Ui.label(this, L.name, 13, Ui.INK);
            name.setSingleLine(true);
            name.setPadding(0, dp(8), 0, dp(8));
            name.setOnClickListener(v -> { st.layer = li; stage.clearSel(); refreshAll(); });
            name.setOnLongClickListener(v -> { renameLayer(li); return true; });
            r.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            TextView eye = Ui.sym(this, L.vis ? "👁" : "—", "Mostrar u ocultar", () -> layerOp(li, "vis", !L.vis));
            eye.setTextSize(14);
            r.addView(eye, new LinearLayout.LayoutParams(dp(36), dp(32)));
            TextView lk = Ui.sym(this, L.lock ? "🔒" : "🔓", "Bloquear", () -> layerOp(li, "lock", !L.lock));
            lk.setTextSize(14);
            r.addView(lk, new LinearLayout.LayoutParams(dp(36), dp(32)));
            TextView out = Ui.sym(this, L.out ? "▢" : "■", "Ver solo el contorno", () -> layerOp(li, "out", !L.out));
            out.setTextSize(14);
            r.addView(out, new LinearLayout.LayoutParams(dp(36), dp(32)));
        }
        LinearLayout b = row();
        btn(b, "＋", "Capa nueva encima", () -> { request(op("layerAdd", "at", st.layer)); st.layer = Math.max(0, st.layer); refreshAll(); });
        btn(b, "✕", "Borrar la capa", () -> {
            if (doc.timeline(st.sym).size() <= 1) { Ui.toast(this, "Queda una sola capa"); return; }
            request(op("layerDel", "l", st.layer));
        });
        btn(b, "▲", "Subir la capa", () -> { if (st.layer > 0) { request(op("layerMove", "l", st.layer, "to", st.layer - 1)); st.layer--; refreshAll(); } });
        btn(b, "▼", "Bajar la capa", () -> {
            if (st.layer < doc.timeline(st.sym).size() - 1) { request(op("layerMove", "l", st.layer, "to", st.layer + 1)); st.layer++; refreshAll(); }
        });
    }

    private void layerOp(int l, String k, Object v) { request(op("layer", "l", l, k, v)); }

    private void renameLayer(int l) {
        MDoc.Layer L = lay(l);
        if (L == null) return;
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(L.name);
        e.setSelectAllOnFocus(true);
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        f.addView(e);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert).setTitle("Nombre de la capa")
                .setView(f).setNegativeButton("Cancelar", null)
                .setPositiveButton("Listo", (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (!n.isEmpty()) layerOp(l, "name", n);
                }).show();
    }

    // ---------------------------------------------------------------- página
    private void pageSection() {
        section("Página");
        LinearLayout r = row();
        final EditText ew = num(r, "An", doc.w), eh = num(r, "Al", doc.h);
        btn(r, "OK", "Cambiar el tamaño de la página", () -> {
            float w = parse(ew), h = parse(eh);
            if (Float.isNaN(w) || Float.isNaN(h)) return;
            setPage(Math.round(w), Math.round(h));
            hideKeyboard();
        });
        LinearLayout p = row();
        btn(p, "16:9", "1280 × 720 (como DUAL Motion)", () -> setPage(1280, 720));
        btn(p, "HD", "1920 × 1080", () -> setPage(1920, 1080));
        btn(p, "Carta", "Carta vertical (816 × 1056, 96 ppp)", () -> setPage(816, 1056));
        btn(p, "□", "Cuadrada 1080 × 1080", () -> setPage(1080, 1080));
        section("Guías");
        LinearLayout g = row();
        int gs = grid();
        for (int v : new int[]{0, 10, 20, 50}) btn(g, (gs == v ? "● " : "") + (v == 0 ? "Sin cuadrícula" : v + " px"), "Cuadrícula", () -> { prefs.edit().putInt("grid", v).apply(); refreshAll(); });
        LinearLayout s = row();
        btn(s, snap() ? "● Pegar a la cuadrícula" : "○ Pegar a la cuadrícula", "Los puntos nuevos se pegan a la cuadrícula", () -> { prefs.edit().putBoolean("snap", !snap()).apply(); refreshAll(); });
        btn(s, rulers() ? "● Reglas" : "○ Reglas", "Reglas en los bordes", () -> { prefs.edit().putBoolean("rulers", !rulers()).apply(); refreshAll(); });
        TextView help = Ui.label(this, "Mouse: rueda = zoom, Mayús+rueda = mover, botón del medio = mover, clic derecho = menú. "
                + "Lápiz: la goma borra, el botón lateral mueve la vista. Teclado: V A Q P Y N R O B K S I E H, Ctrl+Z/Y/C/X/V/D/A/G/S/E, flechas, Supr, espacio = mano.", 11, 0xFF607D8B);
        help.setPadding(0, dp(10), 0, 0);
        side.addView(help);
    }

    private void setPage(int w, int h) {
        if (w < 16 || h < 16 || w > 8000 || h > 8000) { Ui.toast(this, "Tamaño entre 16 y 8000"); return; }
        doc.w = w; doc.h = h;
        MDoc.version++;
        changed();
        stage.fit();
    }

    // ================================================================ órdenes
    private JSONObject op(String name, Object... kv) {
        JSONObject o = new JSONObject();
        try {
            o.put("op", name);
            for (int i = 0; i + 1 < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
            if (st.inSymbol() && !o.has("sym") && !"undo".equals(name) && !"redo".equals(name)) o.put("sym", st.sym);
        } catch (JSONException ignored) { }
        return o;
    }

    private void request(JSONObject o) { submit(o); }

    private void doOp(String name) {
        request(op(name));
        if (stage != null) stage.clearSel();
    }

    @Override public void submit(JSONObject o) {
        if (!doc.apply(o)) return;
        changed();
    }

    private void changed() {
        fileDirty = true;
        if (!doc.images.isEmpty()) Images.need(this, doc);
        if (st.inSymbol() && doc.symbol(st.sym) == null) st.toScene();
        st.layer = Math.max(0, Math.min(st.layer, doc.timeline(st.sym).size() - 1));
        ui.removeCallbacks(saveR);
        ui.postDelayed(saveR, 2000);
        refreshAll();
    }

    private void setTool(int t) {
        st.tool = t;
        stage.toolChanged();
        refreshAll();
    }

    // ================================================================ StageView.Host
    @Override public MDoc doc() { return doc; }
    @Override public State st() { return st; }

    @Override public void picked(int stroke, int fill, float width) {
        st.stroke = stroke; st.fill = fill; st.width = width;
        Ui.toast(this, "Colores tomados");
        refreshAll();
    }

    @Override public void selChanged(int n, MDoc.Shape inst, MDoc.Shape first) {
        selN = n;
        if (first != null && !first.isObj()) { // el panel muestra los colores de lo elegido
            if (first.stroke != 0 || first.fill != 0) { st.stroke = first.stroke; st.fill = first.closed ? first.fill : st.fill; }
            st.width = first.width;
        }
        ui.removeCallbacks(sideR);
        ui.postDelayed(sideR, 60);
    }

    private final Runnable sideR = () -> { buildSide(); refreshStatus(); };

    @Override public void enterSymbol(int layer, int frame, int index) {
        java.util.List<MDoc.Layer> ctx = doc.timeline(st.sym);
        MDoc.Layer PL = layer >= 0 && layer < ctx.size() ? ctx.get(layer) : null;
        MDoc.Pose pp = PL == null ? null : MDoc.pose(PL, frame);
        if (pp == null || index < 0 || index >= pp.key.shapes.size() || !pp.key.shapes.get(index).isInst()) return;
        MDoc.Symbol Y = doc.symbol(pp.key.shapes.get(index).sym);
        if (Y == null) return;
        if (st.inSymbol()) {
            if (Y.id.equals(st.sym)) return;
            for (State.Level v : st.outer) if (v.sym.equals(Y.id)) { Ui.toast(this, "Ese grupo ya está abierto más afuera"); return; }
            State.Level up = new State.Level();
            up.sym = st.sym; up.psym = st.psym; up.pl = st.pl; up.pf = st.pf; up.pi = st.pi;
            st.outer.add(up);
            st.psym = st.sym;
        } else st.psym = "";
        st.pl = layer; st.pf = frame; st.pi = index;
        st.sym = Y.id;
        st.layer = 0;
        st.frame = 0;
        stage.clearSel();
        stage.toolChanged();
        Ui.toast(this, "Editando " + Y.name + ". Toca dos veces fuera o ↩ para volver");
        refreshAll();
    }

    @Override public void exitSymbol() {
        if (!st.inSymbol()) return;
        st.layer = st.pl;
        st.frame = st.pf;
        st.sym = st.psym;
        if (!st.outer.isEmpty()) {
            State.Level up = st.outer.remove(st.outer.size() - 1);
            st.psym = up.psym; st.pl = up.pl; st.pf = up.pf; st.pi = up.pi;
        } else st.psym = "";
        stage.clearSel();
        stage.toolChanged();
        refreshAll();
    }

    @Override public int shownFrame() { return st.frame; }
    @Override public boolean playing() { return false; }

    @Override public String status() {
        MDoc.Layer L = lay(st.layer);
        String s = L == null ? "—" : L.name;
        if (L != null && L.lock) s += "  ·  🔒";
        return s;
    }

    @Override public void hover(float x, float y) {
        hx = x; hy = y;
        refreshStatus();
    }

    @Override public int grid() { return prefs.getInt("grid", 0); }
    @Override public boolean snap() { return prefs.getBoolean("snap", true); }
    @Override public boolean rulers() { return prefs.getBoolean("rulers", true); }
    @Override public boolean spaceHeld() { return space; }

    /** Clic derecho (o mantener en el menú): lo que se puede hacer con lo elegido. */
    @Override public void context(float x, float y) {
        final String[] items = {"Copiar", "Cortar", "Pegar", "Duplicar", "Borrar", "Al frente", "Atrás", "Agrupar",
                "Desagrupar", "Unir", "Perforar", "Elegir todo", "Ver toda la página"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0: stage.copySelection(); break;
                        case 1: stage.cutSelection(); break;
                        case 2: stage.paste(false); break;
                        case 3: stage.duplicate(); break;
                        case 4: stage.deleteSelection(); break;
                        case 5: stage.orderSelection(true); break;
                        case 6: stage.orderSelection(false); break;
                        case 7: stage.convertToSymbol(); break;
                        case 8: stage.breakApart(); break;
                        case 9: stage.pathOp(0); break;
                        case 10: stage.pathOp(2); break;
                        case 11: stage.selectAll(); break;
                        default: stage.fit(); break;
                    }
                }).show();
    }

    @Override public void menu() {
        final String[] items = {"Nuevo dibujo", "Abrir…", "Guardar", "Guardar como…", "Importar imagen…",
                "Exportar a DUAL Motion…", "Exportar SVG…", "Exportar PNG…", "Tamaño real (100 %)", "Buscar actualización",
                "Acerca de DUAL Vector"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("DUAL Vector")
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0: confirmNew(); break;
                        case 1: Files.open(this); break;
                        case 2: Files.save(this, false); break;
                        case 3: Files.save(this, true); break;
                        case 4: addImage(); break;
                        case 5: exportMotion(); break;
                        case 6: Files.exportSvg(this); break;
                        case 7: Files.exportPng(this); break;
                        case 8: stage.actualSize(); break;
                        case 9: Updater.check(this); break;
                        default: about(); break;
                    }
                }).show();
    }

    private void confirmNew() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert).setTitle("Nuevo dibujo")
                .setMessage("Se empieza una página en blanco (↶ lo deshace).")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Nuevo", (d, w) -> {
                    request(op("new"));
                    st.toScene();
                    st.layer = 0;
                    prefs.edit().remove("docUri").putString("docName", "Dibujo.dvx").apply();
                    fileDirty = false;
                    stage.clearSel();
                    stage.fit();
                    refreshAll();
                }).show();
    }

    private void about() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert).setTitle("DUAL Vector")
                .setMessage("Dibujo vectorial para Android. Versión " + Updater.clean(Updater.installed(this))
                        + ".\n\nLos dibujos usan el mismo documento que DUAL Motion: capas, figuras, grupos (símbolos), "
                        + "imágenes y efectos pasan tal cual con \"→ DUAL Motion\".")
                .setPositiveButton("Cerrar", null).show();
    }

    private void exportMotion() {
        final String[] items = {"Capas como capas", "Capas a fotogramas (cada capa visible es un cuadro)",
                "Todo en un símbolo (listo para animarlo)"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Exportar a DUAL Motion (.dmo)")
                .setItems(items, (d, w) -> Files.exportDmo(this, w)).show();
    }

    // ---------------------------------------------------------------- imágenes
    private void addImage() {
        MDoc.Layer L = lay(st.layer);
        if (L == null || L.lock || !L.vis) { Ui.toast(this, "La capa está bloqueada u oculta"); return; }
        Files.pickImage(this);
    }

    void importImage(Uri u) {
        Ui.toast(this, "Cargando la imagen…");
        Images.importUri(this, u, (im, err) -> {
            if (im == null) { Ui.toast(this, "No se pudo cargar la imagen: " + err); return; }
            request(op("imgAdd", "id", im.id, "name", im.name, "ext", im.ext, "w", im.w, "h", im.h));
            float k = Math.min(1f, Math.min(doc.w * 0.8f / im.w, doc.h * 0.8f / im.h));
            float w = im.w * k, h = im.h * k, cx = st.inSymbol() ? 0 : doc.w / 2f, cy = st.inSymbol() ? 0 : doc.h / 2f;
            MDoc.Shape s = new MDoc.Shape();
            s.img = im.id;
            s.n = new float[]{cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, cx - w / 2, cy - h / 2};
            s.stroke = 0;
            s.width = 0;
            try { request(op("add", "l", st.layer, "f", st.frame, "s", s.toJson())); } catch (JSONException ignored) { }
            Ui.toast(this, "Imagen agregada: sirve para calcar (bloquea su capa y dibuja en otra)");
        });
    }

    // ================================================================ teclado (y mouse)
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        View f = getCurrentFocus();
        if (f instanceof EditText) return super.dispatchKeyEvent(e); // escribiendo un número o un nombre
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_SPACE) {
            space = e.getAction() != KeyEvent.ACTION_UP;
            return true;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(e);
        boolean ctrl = e.isCtrlPressed() || e.isMetaPressed(), shift = e.isShiftPressed();
        if (ctrl) {
            switch (k) {
                case KeyEvent.KEYCODE_Z: doOp(shift ? "redo" : "undo"); return true;
                case KeyEvent.KEYCODE_Y: doOp("redo"); return true;
                case KeyEvent.KEYCODE_C: stage.copySelection(); return true;
                case KeyEvent.KEYCODE_X: stage.cutSelection(); return true;
                case KeyEvent.KEYCODE_V: stage.paste(shift); return true;
                case KeyEvent.KEYCODE_D: stage.duplicate(); return true;
                case KeyEvent.KEYCODE_A: stage.selectAll(); refreshAll(); return true;
                case KeyEvent.KEYCODE_G: if (shift) stage.breakApart(); else stage.convertToSymbol(); return true;
                case KeyEvent.KEYCODE_S: Files.save(this, shift); return true;
                case KeyEvent.KEYCODE_O: Files.open(this); return true;
                case KeyEvent.KEYCODE_E: exportMotion(); return true;
                case KeyEvent.KEYCODE_N: confirmNew(); return true;
                case KeyEvent.KEYCODE_EQUALS: case KeyEvent.KEYCODE_PLUS: case KeyEvent.KEYCODE_NUMPAD_ADD: stage.zoomBy(1.25f); return true;
                case KeyEvent.KEYCODE_MINUS: case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: stage.zoomBy(1 / 1.25f); return true;
                case KeyEvent.KEYCODE_0: stage.fit(); return true;
                case KeyEvent.KEYCODE_1: stage.actualSize(); return true;
                case KeyEvent.KEYCODE_RIGHT_BRACKET: stage.orderSelection(true); return true;
                case KeyEvent.KEYCODE_LEFT_BRACKET: stage.orderSelection(false); return true;
                default: return super.dispatchKeyEvent(e);
            }
        }
        float step = shift ? 10 : 1;
        switch (k) {
            case KeyEvent.KEYCODE_DEL: case KeyEvent.KEYCODE_FORWARD_DEL: stage.deleteSelection(); return true;
            case KeyEvent.KEYCODE_ESCAPE: stage.clearSel(); stage.toolChanged(); refreshAll(); return true;
            case KeyEvent.KEYCODE_ENTER: stage.toolChanged(); return true; // termina el trazado de la pluma
            case KeyEvent.KEYCODE_DPAD_LEFT: stage.nudge(-step, 0); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: stage.nudge(step, 0); return true;
            case KeyEvent.KEYCODE_DPAD_UP: stage.nudge(0, -step); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: stage.nudge(0, step); return true;
            case KeyEvent.KEYCODE_V: setTool(State.SEL); return true;
            case KeyEvent.KEYCODE_A: setTool(State.SUB); return true;
            case KeyEvent.KEYCODE_Q: setTool(State.FREE); return true;
            case KeyEvent.KEYCODE_P: setTool(State.PEN); return true;
            case KeyEvent.KEYCODE_Y: setTool(State.PENCIL); return true;
            case KeyEvent.KEYCODE_N: setTool(State.LINE); return true;
            case KeyEvent.KEYCODE_R: setTool(State.RECT); return true;
            case KeyEvent.KEYCODE_O: setTool(State.OVAL); return true;
            case KeyEvent.KEYCODE_B: setTool(State.BRUSH); return true;
            case KeyEvent.KEYCODE_K: setTool(State.BUCKET); return true;
            case KeyEvent.KEYCODE_S: setTool(State.INK); return true;
            case KeyEvent.KEYCODE_I: setTool(State.DROPPER); return true;
            case KeyEvent.KEYCODE_E: setTool(State.ERASER); return true;
            case KeyEvent.KEYCODE_H: setTool(State.HAND); return true;
            default: return super.dispatchKeyEvent(e);
        }
    }
}
