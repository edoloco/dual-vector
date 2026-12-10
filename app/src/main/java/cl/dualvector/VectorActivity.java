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

import org.json.JSONArray;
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
public final class VectorActivity extends Activity implements StageView.Host, Net.Listener {

    /** Papel de este equipo (como en DUAL Motion): principal = panel y herramientas, extendido = la mesa,
     *  solo = todo en una pantalla. */
    public static final String VIEW = "view", EDIT = "edit", SOLO = "solo";
    /** La pantalla está a la vista (LinkService no vuelve a abrirla). */
    static volatile boolean visible;
    private String role;
    private boolean connected, stageShown, keepStage;
    private String connInfo = "";
    /** Principal: lo elegido en la mesa del extendido (para el inspector). */
    private RectF remoteSel;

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
        String r = getIntent().getStringExtra("role");
        if (r == null) r = prefs.getString("role", null);
        if (r == null) { chooseRole(); return; }
        start(r);
    }

    private void start(String r) {
        role = r;
        if (isEdit()) { setShowWhenLocked(true); setTurnScreenOn(true); }
        if (!isView()) restore(); // el dueño del documento (extendido o solo) lo recupera; el principal lo recibe
        buildUi();
        if (!isSolo()) { LinkService.start(this, role); LinkService.attach(this); }
        Images.onChange = () -> { if (stage != null) stage.invalidate(); };
        ui.postDelayed(() -> Crash.showIfAny(this), 800);
        if (!isEdit()) Updater.checkQuiet(this);
        askPermissions();
    }

    boolean isView() { return VIEW.equals(role); }
    boolean isEdit() { return EDIT.equals(role); }
    boolean isSolo() { return SOLO.equals(role); }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        keepStage = false;
        if (role == null) return;
        if (isEdit()) { send("dvVis", "on", true); LinkService.cancelStageNotice(this); }
        else if (isView() && connected) askStage();
    }

    @Override protected void onStop() {
        super.onStop();
        visible = false;
        if (role == null) return;
        if (isEdit()) send("dvVis", "on", false);
        // el principal se fue a segundo plano: la mesa se esconde (no si solo abrió un selector de archivos)
        else if (isView() && connected && !keepStage && !isChangingConfigurations()) send("dvHide");
    }

    @Override public void startActivityForResult(android.content.Intent i, int code, Bundle opts) {
        keepStage = true;
        super.startActivityForResult(i, code, opts);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        LinkService.detach(this);
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (role != null) buildUi(); // de lado: panel a la derecha; parado: panel abajo
    }

    @Override protected void onPause() {
        super.onPause();
        if (role == null) return;
        if (!isView()) saveLocal();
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

    // ================================================================ armar la pantalla
    private int dp(float v) { return Ui.dp(this, v); }

    private void buildUi() {
        if (isEdit()) { buildEdit(); return; }
        if (isView()) { buildView(); return; }
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.WORK);

        root.addView(header(), new LinearLayout.LayoutParams(-1, dp(48)));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        View toolStrip = toolStrip(land);
        newStage();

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

    private StageView newStage() {
        if (stage == null) stage = new StageView(this, this);
        else if (stage.getParent() != null) ((ViewGroup) stage.getParent()).removeView(stage);
        stage.setFocusable(true);
        return stage;
    }

    /** Extendido: solo la mesa, con una botonera chica (deshacer, rehacer, ver la página, mesa ↔ principal). */
    private void buildEdit() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.WORK);
        root.addView(newStage(), new FrameLayout.LayoutParams(-1, -1));
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        Ui.panel(bar, Ui.orange(this));
        for (Object[] b : new Object[][]{{"↶", "Deshacer", (Runnable) () -> doOp("undo")}, {"↷", "Rehacer", (Runnable) () -> doOp("redo")},
                {"⤢", "Ver toda la página", (Runnable) () -> cmd("fit")}, {"⧉", "Duplicar", (Runnable) () -> cmd("duplicate")},
                {"✕", "Borrar lo elegido", (Runnable) () -> cmd("deleteSelection")}}) {
            TextView t = Ui.sym(this, (String) b[0], (String) b[1], (Runnable) b[2]);
            t.setTextColor(0xFFFFFFFF);
            bar.addView(t, new LinearLayout.LayoutParams(dp(42), dp(42)));
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.CENTER_VERTICAL);
        lp.setMargins(0, 0, dp(6), 0);
        root.addView(bar, lp);
        statusT = null;
        side = null;
        title = null;
        tools = null;
        setContentView(root);
        refreshAll();
    }

    /**
     * Principal: herramientas, panel y una vista chica de la página (el navegador). La mesa está en el extendido.
     * De lado: herramientas | panel en dos columnas | navegador. Parado: navegador arriba, herramientas, panel.
     */
    private void buildView() {
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.WORK);
        root.addView(header(), new LinearLayout.LayoutParams(-1, dp(48)));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        stage = null;
        View strip = toolStrip(land);
        ScrollView sideScroll = new ScrollView(this);
        side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setPadding(dp(10), dp(8), dp(10), dp(16));
        sideScroll.addView(side);
        Ui.panel(sideScroll, Ui.glass(this));
        mini = new Mini();
        if (land) {
            body.addView(strip, new LinearLayout.LayoutParams(dp(58), -1));
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, -1, 1);
            sp.setMargins(dp(4), dp(4), dp(4), dp(4));
            body.addView(sideScroll, sp);
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, -1, 0.8f);
            mp.setMargins(dp(4), dp(4), dp(4), dp(4));
            body.addView(mini, mp);
        } else {
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-1, 0, 3);
            mp.setMargins(dp(4), dp(4), dp(4), dp(4));
            body.addView(mini, mp);
            body.addView(strip, new LinearLayout.LayoutParams(-1, dp(52)));
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, 0, 5);
            sp.setMargins(dp(4), dp(4), dp(4), dp(4));
            body.addView(sideScroll, sp);
        }
        statusT = Ui.label(this, "", 12, 0xFFFFFFFF);
        statusT.setPadding(dp(12), 0, dp(12), 0);
        statusT.setGravity(Gravity.CENTER_VERTICAL);
        statusT.setBackgroundColor(0xFF37474F);
        statusT.setOnClickListener(v -> { if (connected) bringStage(); else connectDialog(); });
        root.addView(statusT, new LinearLayout.LayoutParams(-1, dp(24)));
        setContentView(root);
        refreshAll();
    }

    /** Navegador (principal): la página entera en chico. Tocar = la mesa muestra toda la página. */
    private Mini mini;

    private final class Mini extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Mini() {
            super(VectorActivity.this);
            setOnClickListener(v -> cmd("fit"));
            setContentDescription("Vista de la página");
        }
        @Override protected void onDraw(Canvas c) {
            float m = dp(10), w = getWidth() - 2 * m, h = getHeight() - 2 * m;
            if (w <= 0 || h <= 0) return;
            float k = Math.min(w / doc.w, h / doc.h);
            float ox = (getWidth() - doc.w * k) / 2, oy = (getHeight() - doc.h * k) / 2;
            p.setColor(0x33000000);
            c.drawRect(ox + dp(3), oy + dp(4), ox + doc.w * k + dp(3), oy + doc.h * k + dp(4), p);
            p.setColor(0xFFFFFFFF);
            c.drawRect(ox, oy, ox + doc.w * k, oy + doc.h * k, p);
            c.save();
            c.translate(ox, oy);
            c.scale(k, k);
            c.clipRect(0, 0, doc.w, doc.h);
            Render.frame(c, doc, 0, true, true, 1f / k);
            c.restore();
            if (remoteSel != null) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(1.5f));
                p.setColor(Ui.BLUE);
                c.drawRect(ox + remoteSel.left * k, oy + remoteSel.top * k, ox + remoteSel.right * k, oy + remoteSel.bottom * k, p);
                p.setStyle(Paint.Style.FILL);
            }
        }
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
        head(btns, "－", "Alejar (Ctrl+−)", () -> cmd("zoomBy", 1 / 1.25f));
        head(btns, "＋", "Acercar (Ctrl++)", () -> cmd("zoomBy", 1.25f));
        head(btns, "⤢", "Ver toda la página (Ctrl+0)", () -> cmd("fit"));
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
        if (role == null) return;
        for (int i = 0; tools != null && i < tools.length; i++) if (tools[i] != null) tools[i].setOn(i == st.tool);
        refreshTitle();
        buildSide();
        refreshStatus();
        if (stage != null) stage.invalidate();
        if (mini != null && isView()) mini.invalidate();
        if (isView()) { ui.removeCallbacks(stateR); ui.postDelayed(stateR, 40); } // el extendido sigue al principal
    }

    private final Runnable stateR = this::sendState;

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
        if (isView()) s.append("  ·  ").append(connected ? (stageShown ? "● Mesa a la vista" : "○ Mesa oculta (toca para mostrarla)") : "○ " + connInfo + " (toca para conectar)");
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
            cmd("styleSelection", "s"); cmd("styleSelection", "f");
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
        cmd("styleSelection", stroke ? "s" : "f");
        refreshAll();
    }

    private void setWidth(float w) {
        st.width = Math.max(0.25f, Math.min(200, w));
        cmd("styleSelection", "w");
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
        boolean has = selBounds(b);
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
            cmd("setSelectionBox", parse(ex), parse(ey), w, h);
            hideKeyboard();
        });
        LinearLayout r4 = row();
        final EditText er = num(r4, "Giro°", 0);
        btn(r4, "⟳", "Girar lo elegido", () -> { float v = parse(er); if (!Float.isNaN(v) && v != 0) cmd("rotateSelection", v); hideKeyboard(); });
        btn(r4, "⇋", "Voltear horizontal", () -> cmd("flipSelection", true));
        btn(r4, "⇵", "Voltear vertical", () -> cmd("flipSelection", false));

        section("Alinear" + (selN == 1 ? " (a la página)" : ""));
        LinearLayout a1 = row();
        btn(a1, "⇤", "Alinear a la izquierda", () -> cmd("align", 0));
        btn(a1, "↔", "Centrar a lo ancho", () -> cmd("align", 1));
        btn(a1, "⇥", "Alinear a la derecha", () -> cmd("align", 2));
        btn(a1, "⤒", "Alinear arriba", () -> cmd("align", 3));
        btn(a1, "↕", "Centrar a lo alto", () -> cmd("align", 4));
        btn(a1, "⤓", "Alinear abajo", () -> cmd("align", 5));
        LinearLayout a2 = row();
        btn(a2, "Repartir ↔", "Repartir a lo ancho (3 o más)", () -> cmd("align", 6));
        btn(a2, "Repartir ↕", "Repartir a lo alto (3 o más)", () -> cmd("align", 7));

        section("Trazados");
        LinearLayout p1 = row();
        btn(p1, "Unir", "Unir las figuras en una", () -> cmd("pathOp", 0));
        btn(p1, "Intersecar", "Dejar solo lo que comparten", () -> cmd("pathOp", 1));
        LinearLayout p2 = row();
        btn(p2, "Perforar", "La de arriba recorta a las de abajo", () -> cmd("pathOp", 2));
        btn(p2, "Dividir", "Partir las figuras donde se cruzan", () -> cmd("pathOp", 3));

        section("Orden y grupos");
        LinearLayout o1 = row();
        btn(o1, "Al frente", "Traer al frente (Ctrl+])", () -> cmd("orderSelection", true));
        btn(o1, "Atrás", "Enviar atrás (Ctrl+[)", () -> cmd("orderSelection", false));
        LinearLayout o2 = row();
        btn(o2, "Agrupar", "Agrupar como símbolo (Ctrl+G)", () -> cmd("convertToSymbol"));
        btn(o2, "Desagrupar", "Separar el grupo (Ctrl+Mayús+G)", () -> cmd("breakApart"));
        btn(o2, "Editar", "Editar el grupo por dentro", () -> cmd("editSelectedSymbol"));
    }

    private void hideKeyboard() {
        View f = getCurrentFocus();
        if (f == null) return;
        f.clearFocus();
        android.view.inputmethod.InputMethodManager im = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(f.getWindowToken(), 0);
        if (stage != null) stage.requestFocus();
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
            name.setOnClickListener(v -> { st.layer = li; cmd("clearSel"); refreshAll(); });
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
        request(op("page", "w", w, "h", h));
        cmd("fit");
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

    /** Pide una orden del documento: el principal se la pide al extendido (dueño); los demás la aplican. */
    private void request(JSONObject o) {
        if (isView()) {
            if (!connected) { Ui.toast(this, "Sin conexión con la mesa (extendido)"); return; }
            sendState(); // primero el estado (capa, colores…), después la orden
            try { JSONObject m = new JSONObject(o.toString()); m.put("t", "dvReq"); LinkService.send(m); } catch (JSONException ignored) { }
            return;
        }
        submit(o);
    }

    private void doOp(String name) {
        request(op(name));
        cmd("clearSel");
    }

    /** Aplica la orden en este documento (y el extendido la reenvía al principal, en el mismo orden). */
    @Override public void submit(JSONObject o) {
        if (isView()) { request(o); return; }
        if (!applyHere(o)) return;
        if (isEdit()) try { JSONObject m = new JSONObject(o.toString()); m.put("t", "dv"); LinkService.send(m); } catch (JSONException ignored) { }
        changed();
    }

    /** Las órdenes de MDoc, más "page" (tamaño de la página, que MDoc no tiene como orden). */
    private boolean applyHere(JSONObject o) {
        if ("page".equals(o.optString("op"))) {
            int w = o.optInt("w", doc.w), h = o.optInt("h", doc.h);
            if (w < 16 || h < 16) return false;
            doc.w = w; doc.h = h;
            MDoc.version++;
            return true;
        }
        return doc.apply(o);
    }

    private void changed() {
        fileDirty = true;
        if (!doc.images.isEmpty()) Images.need(this, doc);
        if (st.inSymbol() && doc.symbol(st.sym) == null) st.toScene();
        st.layer = Math.max(0, Math.min(st.layer, doc.timeline(st.sym).size() - 1));
        if (!isView()) { ui.removeCallbacks(saveR); ui.postDelayed(saveR, 2000); }
        refreshAll();
    }

    private void setTool(int t) {
        st.tool = t;
        if (stage != null) stage.toolChanged();
        if (isEdit()) send("dvTool", "tool", t); // el principal decide el estado: se le avisa
        refreshAll();
    }

    /**
     * Órdenes sobre la mesa (lo elegido vive en la mesa): alinear, trazados, inspector, portapapeles, zoom…
     * En el principal viajan al extendido como dvCmd; en el extendido y en solo se hacen aquí.
     */
    void cmd(String c, Object... a) {
        JSONArray arr = new JSONArray();
        for (Object v : a) {
            if (v instanceof Float && ((Float) v).isNaN()) arr.put(JSONObject.NULL);
            else if (v instanceof Double && ((Double) v).isNaN()) arr.put(JSONObject.NULL);
            else if (v instanceof Float) { try { arr.put((double) (Float) v); } catch (JSONException ignored) { } }
            else arr.put(v);
        }
        if (isView()) {
            if (!connected) { if (!"fit".equals(c) && !"clearSel".equals(c) && !"toolChanged".equals(c)) Ui.toast(this, "Sin conexión con la mesa (extendido)"); return; }
            sendState();
            send("dvCmd", "c", c, "a", arr);
            return;
        }
        runCmd(c, arr);
    }

    private void runCmd(String c, JSONArray a) {
        if (stage == null) return;
        float n0 = (float) a.optDouble(0, Double.NaN), n1 = (float) a.optDouble(1, Double.NaN);
        switch (c) {
            case "actualSize": stage.actualSize(); break;
            case "align": stage.align(a.optInt(0)); break;
            case "breakApart": stage.breakApart(); break;
            case "clearSel": stage.clearSel(); break;
            case "convertToSymbol": stage.convertToSymbol(); break;
            case "copySelection": stage.copySelection(); break;
            case "cutSelection": stage.cutSelection(); break;
            case "deleteSelection": stage.deleteSelection(); break;
            case "duplicate": stage.duplicate(); break;
            case "editSelectedSymbol": stage.editSelectedSymbol(); break;
            case "fit": stage.fit(); break;
            case "flipSelection": stage.flipSelection(a.optBoolean(0)); break;
            case "nudge": stage.nudge(n0, n1); break;
            case "orderSelection": stage.orderSelection(a.optBoolean(0)); break;
            case "paste": stage.paste(a.optBoolean(0)); break;
            case "pathOp": stage.pathOp(a.optInt(0)); break;
            case "rotateSelection": stage.rotateSelection(n0); break;
            case "selectAll": stage.selectAll(); break;
            case "setSelectionBox": stage.setSelectionBox(n0, n1, (float) a.optDouble(2, Double.NaN), (float) a.optDouble(3, Double.NaN)); break;
            case "styleSelection": stage.styleSelection(a.optString(0)); break;
            case "toolChanged": stage.toolChanged(); break;
            case "zoomBy": stage.zoomBy(n0); break;
            default: break;
        }
        stage.invalidate();
    }

    /** Lo que ocupa lo elegido: en la mesa se mide; en el principal es lo último que informó el extendido. */
    private boolean selBounds(RectF out) {
        if (stage != null) return stage.selectionBounds(out);
        if (remoteSel == null || selN == 0) return false;
        out.set(remoteSel);
        return true;
    }

    // ================================================================ dos teléfonos
    private void send(String t, Object... kv) {
        if (isSolo()) return;
        JSONObject m = new JSONObject();
        try {
            m.put("t", t);
            for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        } catch (JSONException ignored) { }
        LinkService.send(m);
    }

    /** Principal → extendido: herramienta, colores, capa, grupo abierto y guías (lo decide el principal). */
    private void sendState() {
        if (!isView() || !connected) return;
        JSONObject m = st.toJson();
        try {
            m.put("t", "dvState");
            m.put("grid", grid()); m.put("snap", snap()); m.put("rulers", rulers());
        } catch (JSONException ignored) { }
        LinkService.send(m);
    }

    @Override public void onState(boolean on, String info) {
        boolean was = connected;
        connected = on;
        connInfo = on ? "Conectado con " + info : info;
        if (on && !was) {
            if (isEdit()) { // el extendido es dueño del documento: lo manda entero
                send("dvFull", "doc", doc.toJson());
                send("dvVis", "on", visible);
            } else if (isView()) {
                prefs.edit().putString("ip", info).apply();
                sendState();
                if (visible) askStage();
            }
        }
        if (!on) { stageShown = false; remoteSel = null; }
        refreshStatus();
        if (isView()) refreshAll();
    }

    @Override public void onMessage(JSONObject m) {
        String t = m.optString("t");
        switch (t) {
            case "dv": // extendido → principal: una orden ya aplicada allá
                if (isView() && applyHere(m)) changed();
                break;
            case "dvReq": // principal → extendido: pide una orden
                if (isEdit()) { m.remove("t"); submit(m); }
                break;
            case "dvFull":
                if (isView()) {
                    JSONObject d = m.optJSONObject("doc");
                    if (d != null) { doc.load(d); MDoc.version++; Images.need(this, doc); st.layer = Math.min(st.layer, doc.layers.size() - 1); refreshAll(); }
                }
                break;
            case "dvState":
                if (isEdit()) {
                    int was = st.tool;
                    st.from(m);
                    prefs.edit().putInt("grid", m.optInt("grid", grid())).putBoolean("snap", m.optBoolean("snap", snap()))
                            .putBoolean("rulers", m.optBoolean("rulers", rulers())).apply();
                    if (stage != null) { if (was != st.tool) stage.toolChanged(); stage.invalidate(); }
                }
                break;
            case "dvCmd":
                if (isEdit()) runCmd(m.optString("c"), m.optJSONArray("a") != null ? m.optJSONArray("a") : new JSONArray());
                break;
            case "dvTool":
                if (isView()) { st.tool = m.optInt("tool", st.tool); refreshAll(); }
                break;
            case "dvSel": // extendido → principal: qué hay elegido (para el inspector)
                if (isView()) {
                    selN = m.optInt("n");
                    JSONArray b = m.optJSONArray("b");
                    remoteSel = b == null || b.length() < 4 ? null
                            : new RectF((float) b.optDouble(0), (float) b.optDouble(1), (float) b.optDouble(2), (float) b.optDouble(3));
                    if (m.has("sc")) { st.stroke = m.optInt("sc"); st.fill = m.optInt("fc"); st.width = (float) m.optDouble("sw", st.width); }
                    ui.removeCallbacks(sideR);
                    ui.postDelayed(sideR, 60);
                    if (mini != null) mini.invalidate();
                }
                break;
            case "dvPick":
                if (isView()) picked(m.optInt("sc"), m.optInt("fc"), (float) m.optDouble("sw", st.width));
                break;
            case "dvHover":
                if (isView()) { hx = (float) m.optDouble("x"); hy = (float) m.optDouble("y"); refreshStatus(); }
                break;
            case "dvEnter":
                if (isView()) enterSymbol(m.optInt("l"), m.optInt("f"), m.optInt("i"));
                break;
            case "dvExit":
                if (isView()) exitSymbol();
                break;
            case "dvMenu": // ☰ tocado en la mesa: el menú sale en el principal
                if (isView()) menu();
                break;
            case "dvVis":
                if (isView()) { stageShown = m.optBoolean("on"); refreshStatus(); }
                break;
            case "dvHide":
                if (isEdit()) moveTaskToBack(true);
                break;
            case "dvQuit":
                quitHere();
                break;
            case "moMsg":
                Ui.toast(this, m.optString("msg"));
                break;
            default: break;
        }
    }

    /** Principal: pide la mesa al extendido (y lo repite si no aparece). */
    private int stageTries;
    private final Runnable stageRetry = new Runnable() {
        @Override public void run() {
            if (!visible || !connected || stageShown || !isView()) return;
            if (++stageTries <= 2) { send("dvShow"); ui.postDelayed(this, 2500); }
            else Ui.toast(VectorActivity.this, "La mesa no se abrió sola: en el extendido toca el aviso de DUAL Vector");
        }
    };

    private void askStage() {
        send("dvShow");
        ui.removeCallbacks(stageRetry);
        stageTries = 0;
        ui.postDelayed(stageRetry, 2500);
    }

    private void bringStage() {
        if (!connected) { Ui.toast(this, "Sin conexión con el extendido"); return; }
        send("dvShow", "force", true);
        stageShown = false;
        ui.removeCallbacks(stageRetry);
        stageTries = 0;
        ui.postDelayed(stageRetry, 2500);
        Ui.toast(this, "Trayendo la mesa al frente…");
    }

    /** Si el anuncio por WiFi no llega, se escribe a mano la IP del extendido. */
    private void connectDialog() {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setHint("IP del extendido, p. ej. 192.168.1.20");
        e.setText(prefs.getString("ip", ""));
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        f.addView(e);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert).setTitle("Conectar con la mesa")
                .setMessage("Los dos teléfonos deben estar en el mismo WiFi (o uno compartiendo internet al otro). "
                        + "Este teléfono: " + Net.localIp() + ". La IP del extendido sale en su barra de abajo.")
                .setView(f).setNegativeButton("Cancelar", null)
                .setPositiveButton("Conectar", (d, w) -> {
                    String ip = e.getText().toString().trim();
                    if (ip.isEmpty()) return;
                    prefs.edit().putString("ip", ip).apply();
                    LinkService.connectTo(ip);
                }).show();
    }

    /** Avisos (Android 13+) y, en el extendido, "mostrar sobre otras apps" para que la mesa aparezca sola. */
    private void askPermissions() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && !isSolo()
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 5);
        if (isEdit() && !android.provider.Settings.canDrawOverlays(this) && !prefs.getBoolean("overlayAsked", false)) {
            prefs.edit().putBoolean("overlayAsked", true).apply();
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle("Mesa automática")
                    .setMessage("Para que la mesa aparezca sola cuando abras DUAL Vector en el principal, Android pide "
                            + "permitir \"Mostrar sobre otras apps\" para DUAL Vector en este teléfono.")
                    .setNegativeButton("Ahora no", null)
                    .setPositiveButton("Abrir ajustes", (d, w) -> {
                        try {
                            startActivity(new android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception ignored) { }
                    }).show();
        }
    }

    /** Primera vez (o ☰ › Cambiar modo): qué es este equipo. */
    private void chooseRole() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Ui.WORK);
        box.setPadding(dp(24), dp(16), dp(24), dp(16));
        TextView t = Ui.label(this, "DUAL Vector", 30, 0xFFFFFFFF);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        box.addView(t);
        TextView q = Ui.label(this, "¿Cómo vas a dibujar en este equipo?", 16, 0xFFFFFFFF);
        q.setGravity(Gravity.CENTER);
        q.setPadding(0, dp(4), 0, dp(16));
        box.addView(q);
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        row.setGravity(Gravity.CENTER);
        row.addView(roleCard("Principal", "Dos teléfonos: aquí herramientas, colores, inspector y capas", VIEW, true));
        row.addView(roleCard("Extendido", "Dos teléfonos: aquí la mesa para dibujar", EDIT, false));
        row.addView(roleCard("Una sola pantalla", "Teléfono o tableta: todo junto (mouse y lápiz)", SOLO, false));
        ScrollView sv = new ScrollView(this);
        sv.addView(row);
        box.addView(sv);
        setContentView(box);
    }

    private View roleCard(String title, String sub, final String r, boolean orange) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(16), dp(18), dp(16), dp(18));
        Ui.panel(c, orange ? Ui.orange(this) : Ui.glass(this));
        TextView a = Ui.label(this, title, 20, orange ? 0xFFFFFFFF : Ui.INK);
        a.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        a.setGravity(Gravity.CENTER);
        TextView b = Ui.label(this, sub, 13, orange ? 0xFFFFFFFF : 0xFF555555);
        b.setGravity(Gravity.CENTER);
        c.addView(a);
        c.addView(b);
        c.setOnClickListener(v -> { prefs.edit().putString("role", r).apply(); recreate(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(210), dp(130));
        lp.setMargins(dp(8), dp(6), dp(8), dp(6));
        c.setLayoutParams(lp);
        return c;
    }

    /** ☰ › Cambiar modo: se olvida el papel y se vuelve a elegir. */
    private void changeRole() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert).setTitle("Cambiar modo")
                .setMessage("Ahora: " + (isView() ? "Principal (dos teléfonos)" : isEdit() ? "Extendido (dos teléfonos)" : "Una sola pantalla")
                        + ".\n\nEl dibujo se mantiene. Con dos teléfonos, el extendido es el que guarda el dibujo de trabajo.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Elegir de nuevo", (d, w) -> {
                    if (!isView()) saveLocal();
                    prefs.edit().remove("role").apply();
                    if (!isSolo()) { send("dvQuit"); LinkService.stop(this); }
                    recreate();
                }).show();
    }

    /** ⏻: cierra en los dos teléfonos. */
    private void quitAll() {
        send("dvQuit");
        quitHere();
    }

    private void quitHere() {
        if (!isView()) saveLocal();
        LinkService.stop(this);
        finishAndRemoveTask();
    }

    // ================================================================ StageView.Host
    @Override public MDoc doc() { return doc; }
    @Override public State st() { return st; }

    @Override public void picked(int stroke, int fill, float width) {
        st.stroke = stroke; st.fill = fill; st.width = width;
        if (isEdit()) { send("dvPick", "sc", stroke, "fc", fill, "sw", (double) width); return; }
        Ui.toast(this, "Colores tomados");
        refreshAll();
    }

    @Override public void selChanged(int n, MDoc.Shape inst, MDoc.Shape first) {
        selN = n;
        if (first != null && !first.isObj()) { // el panel muestra los colores de lo elegido
            if (first.stroke != 0 || first.fill != 0) { st.stroke = first.stroke; st.fill = first.closed ? first.fill : st.fill; }
            st.width = first.width;
        }
        if (isEdit()) { // el inspector está en el principal: se le manda lo elegido
            RectF b = new RectF();
            JSONArray arr = null;
            if (n > 0 && stage != null && stage.selectionBounds(b)) {
                arr = new JSONArray();
                try { arr.put((double) b.left).put((double) b.top).put((double) b.right).put((double) b.bottom); } catch (JSONException ignored) { }
            }
            JSONObject m = new JSONObject();
            try {
                m.put("t", "dvSel"); m.put("n", n);
                if (arr != null) m.put("b", arr);
                if (first != null && !first.isObj()) { m.put("sc", st.stroke); m.put("fc", st.fill); m.put("sw", (double) st.width); }
            } catch (JSONException ignored) { }
            LinkService.send(m);
            return;
        }
        ui.removeCallbacks(sideR);
        ui.postDelayed(sideR, 60);
    }

    private final Runnable sideR = () -> { buildSide(); refreshStatus(); };

    @Override public void enterSymbol(int layer, int frame, int index) {
        if (isEdit()) { send("dvEnter", "l", layer, "f", frame, "i", index); return; } // lo decide el principal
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
        cmd("clearSel");
        cmd("toolChanged");
        Ui.toast(this, "Editando " + Y.name + ". Toca dos veces fuera o ↩ para volver");
        refreshAll();
    }

    @Override public void exitSymbol() {
        if (isEdit()) { send("dvExit"); return; }
        if (!st.inSymbol()) return;
        st.layer = st.pl;
        st.frame = st.pf;
        st.sym = st.psym;
        if (!st.outer.isEmpty()) {
            State.Level up = st.outer.remove(st.outer.size() - 1);
            st.psym = up.psym; st.pl = up.pl; st.pf = up.pf; st.pi = up.pi;
        } else st.psym = "";
        cmd("clearSel");
        cmd("toolChanged");
        refreshAll();
    }

    @Override public int shownFrame() { return st.frame; }
    @Override public boolean playing() { return false; }

    @Override public String status() {
        MDoc.Layer L = lay(st.layer);
        String s = L == null ? "—" : L.name;
        if (L != null && L.lock) s += "  ·  🔒";
        if (isEdit()) s += connected ? "  ·  ● Principal" : "  ·  ○ Sin principal (" + Net.localIp() + ")";
        return s;
    }

    private long lastHover;

    @Override public void hover(float x, float y) {
        hx = x; hy = y;
        if (isEdit()) {
            long now = System.currentTimeMillis();
            if (now - lastHover > 80) { lastHover = now; send("dvHover", "x", Math.round(x * 10) / 10.0, "y", Math.round(y * 10) / 10.0); }
            return;
        }
        refreshStatus();
    }

    @Override public int grid() { return prefs.getInt("grid", 0); }
    @Override public boolean snap() { return prefs.getBoolean("snap", true); }
    @Override public boolean rulers() { return prefs.getBoolean("rulers", true); }
    @Override public boolean spaceHeld() { return space; }

    /** Clic derecho (o mantener en el menú): lo que se puede hacer con lo elegido. Sale en la mesa. */
    @Override public void context(float x, float y) {
        final String[] items = {"Copiar", "Cortar", "Pegar", "Duplicar", "Borrar", "Al frente", "Atrás", "Agrupar",
                "Desagrupar", "Unir", "Perforar", "Elegir todo", "Ver toda la página"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setItems(items, (d, w) -> {
                    String[] c = {"copySelection", "cutSelection", "paste", "duplicate", "deleteSelection", "orderSelection",
                            "orderSelection", "convertToSymbol", "breakApart", "pathOp", "pathOp", "selectAll", "fit"};
                    Object[] arg = w == 5 ? new Object[]{true} : w == 6 ? new Object[]{false} : w == 2 ? new Object[]{false}
                            : w == 9 ? new Object[]{0} : w == 10 ? new Object[]{2} : new Object[0];
                    JSONArray a = new JSONArray();
                    for (Object o : arg) a.put(o);
                    runCmd(c[w], a);
                }).show();
    }

    @Override public void menu() {
        if (isEdit()) { // la mesa no tiene panel: el menú es el de la mesa, o el principal si está conectado
            final String[] items = {"Ver toda la página", "Tamaño real (100 %)", "Deshacer", "Rehacer",
                    connected ? "Mostrar el menú en el principal" : "Sin principal: IP " + Net.localIp(), "Cambiar modo", "Cerrar DUAL Vector"};
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert).setTitle("Mesa")
                    .setItems(items, (d, w) -> {
                        switch (w) {
                            case 0: cmd("fit"); break;
                            case 1: cmd("actualSize"); break;
                            case 2: doOp("undo"); break;
                            case 3: doOp("redo"); break;
                            case 4: if (connected) send("dvMenu"); break;
                            case 5: changeRole(); break;
                            default: quitAll(); break;
                        }
                    }).show();
            return;
        }
        final String[] items = {"Nuevo dibujo", "Abrir…", "Guardar", "Guardar como…", "Importar imagen…",
                "Exportar a DUAL Motion…", "Exportar SVG…", "Exportar PNG…", "Tamaño real (100 %)",
                isView() ? "Conexión con la mesa…" : "Modo: una sola pantalla", "Cambiar modo (uno o dos teléfonos)",
                "Buscar actualización", "Acerca de DUAL Vector", "Cerrar DUAL Vector"};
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
                        case 8: cmd("actualSize"); break;
                        case 9: if (isView()) connectDialog(); else changeRole(); break;
                        case 10: changeRole(); break;
                        case 11: Updater.check(this); break;
                        case 12: about(); break;
                        default: quitAll(); break;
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
                    cmd("clearSel");
                    cmd("fit");
                    refreshAll();
                }).show();
    }

    private void about() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert).setTitle("DUAL Vector")
                .setMessage("Dibujo vectorial para Android, en una pantalla o en dos teléfonos. Versión "
                        + Updater.clean(Updater.installed(this))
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

    /** La imagen se elige donde está el panel (principal o solo); con dos teléfonos el archivo viaja antes. */
    void importImage(Uri u) {
        Ui.toast(this, "Cargando la imagen…");
        Images.importUri(this, u, (im, err) -> {
            if (im == null) { Ui.toast(this, "No se pudo cargar la imagen: " + err); return; }
            if (isView()) Images.sendFile(this, im.id, im.ext);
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

    /** Abrir un archivo: con dos teléfonos se manda al extendido como orden "load" (se puede deshacer). */
    void loadDoc(MDoc d) {
        if (isView()) {
            for (MDoc.Image im : d.images) Images.sendFile(this, im.id, im.ext);
            request(op("load", "doc", d.toJson()));
        } else {
            doc.replaceWith(d);
            changed();
        }
        st.toScene();
        st.layer = 0;
        st.frame = 0;
        Images.need(this, doc);
        fileDirty = false;
        cmd("clearSel");
        cmd("fit");
        refreshAll();
        if (!isView()) saveLocal();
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
                case KeyEvent.KEYCODE_C: cmd("copySelection"); return true;
                case KeyEvent.KEYCODE_X: cmd("cutSelection"); return true;
                case KeyEvent.KEYCODE_V: cmd("paste", shift); return true;
                case KeyEvent.KEYCODE_D: cmd("duplicate"); return true;
                case KeyEvent.KEYCODE_A: cmd("selectAll"); refreshAll(); return true;
                case KeyEvent.KEYCODE_G: if (shift) cmd("breakApart"); else cmd("convertToSymbol"); return true;
                case KeyEvent.KEYCODE_S: Files.save(this, shift); return true;
                case KeyEvent.KEYCODE_O: Files.open(this); return true;
                case KeyEvent.KEYCODE_E: exportMotion(); return true;
                case KeyEvent.KEYCODE_N: confirmNew(); return true;
                case KeyEvent.KEYCODE_EQUALS: case KeyEvent.KEYCODE_PLUS: case KeyEvent.KEYCODE_NUMPAD_ADD: cmd("zoomBy", 1.25f); return true;
                case KeyEvent.KEYCODE_MINUS: case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: cmd("zoomBy", 1 / 1.25f); return true;
                case KeyEvent.KEYCODE_0: cmd("fit"); return true;
                case KeyEvent.KEYCODE_1: cmd("actualSize"); return true;
                case KeyEvent.KEYCODE_RIGHT_BRACKET: cmd("orderSelection", true); return true;
                case KeyEvent.KEYCODE_LEFT_BRACKET: cmd("orderSelection", false); return true;
                default: return super.dispatchKeyEvent(e);
            }
        }
        float step = shift ? 10 : 1;
        switch (k) {
            case KeyEvent.KEYCODE_DEL: case KeyEvent.KEYCODE_FORWARD_DEL: cmd("deleteSelection"); return true;
            case KeyEvent.KEYCODE_ESCAPE: cmd("clearSel"); cmd("toolChanged"); refreshAll(); return true;
            case KeyEvent.KEYCODE_ENTER: cmd("toolChanged"); return true; // termina el trazado de la pluma
            case KeyEvent.KEYCODE_DPAD_LEFT: cmd("nudge", -step, 0); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: cmd("nudge", step, 0); return true;
            case KeyEvent.KEYCODE_DPAD_UP: cmd("nudge", 0, -step); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: cmd("nudge", 0, step); return true;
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
