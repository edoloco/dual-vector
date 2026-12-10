package cl.dualvector;

import android.graphics.Matrix;

import java.util.List;
import java.util.Locale;

/**
 * Exportar la página como SVG (para la web, otros programas de dibujo o cortadoras). Las figuras salen como
 * trazados Bézier tal cual (sin pasar a puntos), los símbolos como grupos y las imágenes incrustadas en base64.
 */
final class Svg {
    private Svg() { }

    static String of(MDoc d) {
        StringBuilder b = new StringBuilder(4096);
        b.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        b.append(String.format(Locale.US, "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" width=\"%d\" height=\"%d\" viewBox=\"0 0 %d %d\">\n",
                d.w, d.h, d.w, d.h));
        b.append("<!-- DUAL Vector -->\n");
        Render.use(d);
        timeline(b, d, d.layers, 0, 0, "  ");
        b.append("</svg>\n");
        return b.toString();
    }

    /** Capas de abajo hacia arriba (en el documento la 0 es la de arriba). */
    private static void timeline(StringBuilder b, MDoc d, List<MDoc.Layer> T, int f, int depth, String ind) {
        if (depth > 8) return;
        for (int i = T.size() - 1; i >= 0; i--) {
            MDoc.Layer L = T.get(i);
            if (L.audio || !L.vis) continue;
            MDoc.Pose p = MDoc.pose(L, f);
            if (p == null || p.key.shapes.isEmpty()) continue;
            b.append(ind).append("<g id=\"").append(esc(L.name)).append('"');
            Matrix m = Render.matrix(p, null);
            if (!m.isIdentity()) b.append(" transform=\"").append(matrix(m)).append('"');
            if (p.alpha < 1) b.append(String.format(Locale.US, " opacity=\"%.3f\"", p.alpha));
            b.append(">\n");
            for (MDoc.Shape s : p.key.shapes) shape(b, d, s, p.frame - p.keyFrame, depth, ind + "  ");
            b.append(ind).append("</g>\n");
        }
    }

    private static void shape(StringBuilder b, MDoc d, MDoc.Shape s, int elapsed, int depth, String ind) {
        if (s.isInst()) {
            MDoc.Symbol Y = d.symbol(s.sym);
            if (Y == null) return;
            b.append(ind).append(String.format(Locale.US, "<g class=\"simbolo\" data-nombre=\"%s\" transform=\"translate(%s %s)\">\n",
                    esc(Y.name), num(s.n[0]), num(s.n[1])));
            timeline(b, d, Y.layers, MDoc.symFrame(s, elapsed, MDoc.length(Y.layers)), depth + 1, ind + "  ");
            b.append(ind).append("</g>\n");
            return;
        }
        if (s.isImg()) {
            MDoc.Image im = d.image(s.img);
            if (im == null) return;
            android.graphics.RectF r = Render.imgRect(s, new android.graphics.RectF());
            String data = base64(Images.file(Images.app(), im.id, im.ext));
            if (data == null) return;
            b.append(ind).append(String.format(Locale.US, "<image x=\"%s\" y=\"%s\" width=\"%s\" height=\"%s\" preserveAspectRatio=\"none\" xlink:href=\"data:image/%s;base64,%s\"/>\n",
                    num(r.left), num(r.top), num(r.width()), num(r.height()), "jpg".equals(im.ext) ? "jpeg" : "png", data));
            return;
        }
        b.append(ind).append("<path d=\"").append(pathData(s)).append('"');
        boolean fills = s.closed && s.fill != 0, strokes = s.stroke != 0 && !s.brush;
        if (s.brush) fills = false;
        b.append(" fill=\"").append(fills ? rgb(s.fill) : "none").append('"');
        if (fills && alpha(s.fill) < 1) b.append(String.format(Locale.US, " fill-opacity=\"%.3f\"", alpha(s.fill)));
        if (fills && s.sub != null) b.append(" fill-rule=\"evenodd\"");
        if (s.brush) { // trazo de pincel antiguo: una línea gruesa redonda del color del pincel
            b.append(" stroke=\"").append(rgb(s.stroke)).append("\" stroke-width=\"").append(num(s.width))
                    .append("\" stroke-linecap=\"round\" stroke-linejoin=\"round\"");
        } else if (strokes) {
            b.append(" stroke=\"").append(rgb(s.stroke)).append("\" stroke-width=\"").append(num(s.width))
                    .append("\" stroke-linecap=\"round\" stroke-linejoin=\"round\"");
            if (alpha(s.stroke) < 1) b.append(String.format(Locale.US, " stroke-opacity=\"%.3f\"", alpha(s.stroke)));
        }
        b.append("/>\n");
    }

    /** M … C … Z por cada contorno (los huecos son contornos extra). */
    static String pathData(MDoc.Shape s) {
        StringBuilder b = new StringBuilder();
        int c = s.count();
        int[] starts = s.sub == null ? new int[0] : s.sub;
        int a = 0;
        for (int k = 0; k <= starts.length; k++) {
            int e = k < starts.length ? starts[k] : c;
            contour(b, s.n, a, e, s.closed);
            a = e;
        }
        return b.toString().trim();
    }

    private static void contour(StringBuilder b, float[] n, int from, int to, boolean closed) {
        if (to - from <= 0) return;
        int o = from * 6;
        b.append('M').append(num(n[o])).append(' ').append(num(n[o + 1])).append(' ');
        for (int i = from + 1; i < to; i++) {
            int p = (i - 1) * 6, q = i * 6;
            b.append('C').append(num(n[p + 4])).append(' ').append(num(n[p + 5])).append(' ')
                    .append(num(n[q + 2])).append(' ').append(num(n[q + 3])).append(' ')
                    .append(num(n[q])).append(' ').append(num(n[q + 1])).append(' ');
        }
        if (closed && to - from > 2) {
            int p = (to - 1) * 6;
            b.append('C').append(num(n[p + 4])).append(' ').append(num(n[p + 5])).append(' ')
                    .append(num(n[o + 2])).append(' ').append(num(n[o + 3])).append(' ')
                    .append(num(n[o])).append(' ').append(num(n[o + 1])).append(" Z ");
        }
    }

    private static String matrix(Matrix m) {
        float[] v = new float[9];
        m.getValues(v);
        return "matrix(" + num(v[0]) + " " + num(v[3]) + " " + num(v[1]) + " " + num(v[4]) + " " + num(v[2]) + " " + num(v[5]) + ")";
    }

    private static String num(float v) {
        float r = Math.round(v * 100) / 100f;
        if (r == (long) r) return Long.toString((long) r);
        return String.format(Locale.US, "%.2f", r);
    }

    private static String rgb(int c) { return String.format(Locale.US, "#%06X", c & 0xFFFFFF); }
    private static float alpha(int c) { return ((c >>> 24) & 0xFF) / 255f; }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String base64(java.io.File f) {
        if (f == null || !f.isFile() || f.length() > 20_000_000) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] all = new byte[(int) f.length()];
            int off = 0, n;
            while (off < all.length && (n = in.read(all, off, all.length - off)) > 0) off += n;
            return android.util.Base64.encodeToString(all, android.util.Base64.NO_WRAP);
        } catch (Exception e) { return null; }
    }
}
