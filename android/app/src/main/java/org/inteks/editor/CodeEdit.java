package org.inteks.editor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.Layout;
import android.text.Spannable;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.CharacterStyle;
import android.text.style.ReplacementSpan;
import android.text.style.UpdateAppearance;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.OverScroller;

/**
 * Textfeld des Editors: Festbreitenschrift, Zeilennummern-Spalte links (logische Zeilen, auch bei Umbruch),
 * Tab-Taste fügt ein Tabzeichen ein, meldet Cursorwechsel für die Statuszeile.
 * Eigene Scrollbars (immer sichtbar, mit Finger/Maus ziehbar) und Wisch-Schwung wie im Browser.
 * Kommentare grau je nach Dateiendung (Comments.java), kurz nach dem Tippen neu berechnet.
 */
public class CodeEdit extends EditText {

    public interface Listener {
        void onCursorChanged(CodeEdit e);

        /** Tipp auf ein U+XXXX-Kästchen (Bereich des Zeichens). */
        default void onCodeTap(CodeEdit e, int start, int end) {
        }

        /** Mit dem Finger gescrollt (Wischen oder Schwung) - für die Sprungknöpfe ↑/↓. */
        default void onFingerScroll(CodeEdit e) {
        }

        /** Strg+Klick auf einen Link (Links.java): ganze URL öffnen. */
        default void onLinkClick(CodeEdit e, String url) {
        }
    }

    Listener listener;
    private final Paint numPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gutterPaint = new Paint();
    private boolean lineNumbers = true;
    private int[] lineStarts = {0};
    private int lineCount = 1;
    private int gutterW;
    private final int pad;
    // Sonderzeichen: Leerzeichen ·, Tab →, Zeilenende (CRLF/LF/CR); unsichtbare/exotische Zeichen als <U+XXXX>
    private boolean showSpecial, emojiCodes;
    private String eolLabel = "CRLF";
    private final Paint wsPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint eolPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int changeStart = -1, changeEnd = -1;
    // Kommentare grau: Stil nach Dateiendung, null = aus
    private Comments.Style commentStyle;
    private String commentName;
    private static final int COMMENT_MAX = 2_000_000; // größere Texte nicht färben
    private final Runnable commentRun = this::applyComments;
    private final Runnable linkRun = this::applyLinks;

    // Scrollbars + Schwung. Bewusst ohne Initialisierer: TextView kann setHorizontallyScrolling schon im
    // Super-Konstruktor aufrufen, Feld-Initialisierer würden den Wert danach wieder überschreiben.
    private boolean ready, hScroll;
    private int barW, hitFinger, hitThumb, thumbMin, minFling, maxFling;
    private final Paint trackPaint = new Paint();
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbActivePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private OverScroller fling;
    private boolean flingX, flingY;
    private VelocityTracker velocity;
    /** Laufende Geste: 0 normal (TextView), 1 senkrechter Griff, 2 waagerechter Griff, 3 Schwung abgefangen. */
    private int drag;
    private float grab, lastX, lastY;
    private int downSX, downSY, downSelS, downSelE;
    private boolean multiTouch;
    private int textVersion, cVer = -1, cFirst, cLast, cRight;
    private Layout cLayout;

    public CodeEdit(Context c) {
        super(c);
        pad = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 6, getResources().getDisplayMetrics());
        setTypeface(Typeface.MONOSPACE);
        numPaint.setTypeface(Typeface.MONOSPACE);
        setGravity(Gravity.TOP | Gravity.START);
        setBackground(null);
        setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        float dp = getResources().getDisplayMetrics().density;
        barW = Math.round(14 * dp);
        hitFinger = Math.round(32 * dp);
        hitThumb = Math.round(14 * dp);
        thumbMin = Math.round(36 * dp);
        ViewConfiguration vc = ViewConfiguration.get(c);
        minFling = vc.getScaledMinimumFlingVelocity();
        maxFling = vc.getScaledMaximumFlingVelocity();
        fling = new OverScroller(c);
        ready = true;
        setHorizontallyScrolling(true);
        setVerticalScrollBarEnabled(false); // ersetzt durch eigene, immer sichtbare Leisten (drawBars)
        setHorizontalScrollBarEnabled(false);
        addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence s, int a, int b, int c) {
                changeStart = changeStart < 0 ? a : Math.min(changeStart, a);
                changeEnd = Math.max(changeEnd, a + c);
            }

            public void afterTextChanged(Editable s) {
                recomputeLines();
                if (changeStart >= 0 && (showSpecial || emojiCodes)) applyCodeSpans(changeStart, changeEnd);
                if (commentStyle != null) scheduleComments(300);
                removeCallbacks(linkRun);
                postDelayed(linkRun, 300);
                changeStart = changeEnd = -1;
                textVersion++;
                stopFling();
            }
        });
        updateGutter();
    }

    void setLineNumbers(boolean on) {
        lineNumbers = on;
        updateGutter();
    }

    void setGutterColors(int bg, int text) {
        gutterPaint.setColor(bg);
        numPaint.setColor(text);
        wsPaint.setColor((text & 0x00FFFFFF) | 0xA0000000);
        trackPaint.setColor((text & 0x00FFFFFF) | 0x18000000);
        thumbPaint.setColor((text & 0x00FFFFFF) | 0x80000000);
        thumbActivePaint.setColor((text & 0x00FFFFFF) | 0xD0000000);
        eolPaint.setColor((text & 0x00FFFFFF) | 0xB0000000);
        invalidate();
    }

    /** Sonderzeichen anzeigen / Emoji als Code. */
    void setSpecial(boolean special, boolean emoji) {
        if (special == showSpecial && emoji == emojiCodes) return;
        showSpecial = special;
        emojiCodes = emoji;
        applyCodeSpans(0, length());
        invalidate();
    }

    /** Dateiname des Tabs: bestimmt, welche Kommentare grau werden (auch nach Umbenennen). */
    void setFileName(String name) {
        if (name == null ? commentName == null : name.equals(commentName)) return;
        commentName = name;
        Comments.Style st = Comments.forName(name);
        if (st == commentStyle) return;
        commentStyle = st;
        scheduleComments(0);
    }

    private void scheduleComments(int delayMs) {
        removeCallbacks(commentRun);
        postDelayed(commentRun, delayMs);
    }

    /** Graue Kommentar-Spans neu setzen; nur geänderte Bereiche werden angefasst (große Dateien bleiben flüssig). */
    private void applyComments() {
        Editable t = getText();
        if (t == null) return;
        CommentSpan[] old = t.getSpans(0, t.length(), CommentSpan.class);
        int[] r = commentStyle == null || t.length() > COMMENT_MAX ? new int[1] : Comments.scan(t, commentStyle);
        java.util.HashMap<Long, CommentSpan> keep = new java.util.HashMap<>();
        for (CommentSpan sp : old) keep.put(((long) t.getSpanStart(sp) << 32) | t.getSpanEnd(sp), sp);
        for (int k = 1; k < r[0]; k += 2) {
            if (r[k + 1] <= r[k]) continue;
            long key = ((long) r[k] << 32) | r[k + 1];
            if (keep.remove(key) == null) t.setSpan(new CommentSpan(), r[k], r[k + 1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        for (CommentSpan sp : keep.values()) t.removeSpan(sp);
    }

    /** Links dezent unterstreichen (Links.java); wie bei den Kommentaren nur geänderte Spans anfassen. */
    private void applyLinks() {
        Editable t = getText();
        if (t == null) return;
        LinkSpan[] old = t.getSpans(0, t.length(), LinkSpan.class);
        int[] r = t.length() > Links.MAX ? new int[]{1} : Links.scan(t);
        java.util.HashMap<Long, LinkSpan> keep = new java.util.HashMap<>();
        for (LinkSpan sp : old) keep.put(((long) t.getSpanStart(sp) << 32) | t.getSpanEnd(sp), sp);
        for (int k = 1; k < r[0]; k += 2) {
            long key = ((long) r[k] << 32) | r[k + 1];
            if (keep.remove(key) == null) t.setSpan(new LinkSpan(), r[k], r[k + 1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        for (LinkSpan sp : keep.values()) t.removeSpan(sp);
    }

    /** Unterstrichen in Textfarbe. Kein ParcelableSpan: geht beim Kopieren nicht mit (nur reiner Text). */
    static final class LinkSpan extends CharacterStyle implements UpdateAppearance {
        @Override
        public void updateDrawState(TextPaint tp) {
            tp.setUnderlineText(true);
        }
    }

    /**
     * Texteditor, kein Word: Einfügen immer als reiner Text, sonst kämen Formatierungen aus Browser & Co. mit
     * (und beim nächsten Kopieren wieder hinaus). Kopieren ist schon rein, unsere Spans sind nicht Parcelable.
     */
    @Override
    public boolean onTextContextMenuItem(int id) {
        if (id == android.R.id.paste) id = android.R.id.pasteAsPlainText;
        return super.onTextContextMenuItem(id);
    }

    /** Grau für Kommentare. Absichtlich kein ParcelableSpan: geht beim Kopieren nicht in die Zwischenablage mit. */
    static final class CommentSpan extends CharacterStyle implements UpdateAppearance {
        @Override
        public void updateDrawState(TextPaint tp) {
            tp.setColor(Comments.GRAY);
        }
    }

    void setEolLabel(String label) {
        if (label.equals(eolLabel)) return;
        eolLabel = label;
        if (showSpecial) invalidate();
    }

    /** Zeichen, die man sonst nicht sieht: Steuer-/Formatzeichen (Zero-Width, BOM, Bidi, weiches Trennzeichen),
     *  Leerzeichen-Varianten (geschütztes Leerzeichen u. a.), Zeilen-/Absatztrenner. Tab/Zeilenumbruch nicht. */
    static boolean invisible(int cp) {
        if (cp == '\t' || cp == '\n' || cp == ' ') return false;
        int t = Character.getType(cp);
        return t == Character.CONTROL || t == Character.FORMAT || t == Character.SPACE_SEPARATOR
                || t == Character.LINE_SEPARATOR || t == Character.PARAGRAPH_SEPARATOR;
    }

    static boolean emoji(int cp) {
        return (cp >= 0x1F000 && cp <= 0x1FAFF) || (cp >= 0x2600 && cp <= 0x27BF) || (cp >= 0x2B00 && cp <= 0x2BFF)
                || cp == 0xFE0F || cp == 0x20E3 || (cp >= 0xE0020 && cp <= 0xE007F);
    }

    /** Ersetzt die Darstellung (nicht den Text!) von Sonderzeichen im Bereich durch <U+XXXX>. */
    private void applyCodeSpans(int from, int to) {
        Editable t = getText();
        if (t == null) return;
        int len = t.length();
        from = Math.max(0, Math.min(from, len));
        to = Math.max(from, Math.min(to, len));
        while (from > 0 && t.charAt(from - 1) != '\n') from--; // ganze Zeilen
        while (to < len && t.charAt(to) != '\n') to++;
        for (CodeSpan old : t.getSpans(from, to, CodeSpan.class)) t.removeSpan(old);
        if (!showSpecial && !emojiCodes) return;
        for (int i = from; i < to; ) {
            int cp = Character.codePointAt(t, i);
            int n = Character.charCount(cp);
            if ((showSpecial && invisible(cp)) || (emojiCodes && emoji(cp)))
                t.setSpan(new CodeSpan(String.format("U+%04X", cp), eolPaint), i, Math.min(len, i + n), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            i += n;
        }
    }

    /** Zeichnet ein Zeichen als kleines Kästchen mit seinem Code. */
    static class CodeSpan extends ReplacementSpan {
        final String label;
        final Paint color;

        CodeSpan(String label, Paint color) {
            this.label = label;
            this.color = color;
        }

        private float labelSize(Paint p) {
            return p.getTextSize() * 0.7f;
        }

        @Override
        public int getSize(Paint p, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            float old = p.getTextSize();
            p.setTextSize(labelSize(p));
            int w = (int) Math.ceil(p.measureText(label) + old * 0.4f);
            p.setTextSize(old);
            if (fm != null) p.getFontMetricsInt(fm);
            return w;
        }

        @Override
        public void draw(Canvas c, CharSequence text, int start, int end, float x, int top, int y, int bottom, Paint p) {
            float old = p.getTextSize();
            int oldColor = p.getColor();
            Paint.Style oldStyle = p.getStyle();
            float w = getSize(p, text, start, end, null);
            p.setColor(color.getColor());
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, old / 14f));
            c.drawRoundRect(x + old * 0.1f, top + (bottom - top) * 0.12f, x + w - old * 0.1f, bottom - (bottom - top) * 0.12f, old * 0.2f, old * 0.2f, p);
            p.setStyle(Paint.Style.FILL);
            p.setTextSize(labelSize(p));
            c.drawText(label, x + old * 0.2f, y - (old - labelSize(p)) * 0.35f, p);
            p.setTextSize(old);
            p.setColor(oldColor);
            p.setStyle(oldStyle);
        }
    }

    void setFontSp(float sp) {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        updateGutter();
    }

    int lineCount() {
        return lineCount;
    }

    /** 0-basierte logische Zeile eines Zeichens. */
    int lineOf(int offset) {
        int lo = 0, hi = lineCount - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (lineStarts[mid] <= offset) lo = mid;
            else hi = mid - 1;
        }
        return lo;
    }

    int lineStart(int line) {
        return lineStarts[Math.max(0, Math.min(line, lineCount - 1))];
    }

    private void recomputeLines() {
        CharSequence t = getText();
        int n = 1;
        for (int i = 0; i < t.length(); i++) if (t.charAt(i) == '\n') n++;
        int[] a = new int[n];
        int k = 1;
        for (int i = 0; i < t.length(); i++) if (t.charAt(i) == '\n') a[k++] = i + 1;
        int oldDigits = String.valueOf(lineCount).length();
        lineStarts = a;
        lineCount = n;
        if (String.valueOf(n).length() != oldDigits) updateGutter();
    }

    private void updateGutter() {
        numPaint.setTextSize(getTextSize() * 0.85f);
        wsPaint.setTextSize(getTextSize());
        wsPaint.setTypeface(Typeface.MONOSPACE);
        eolPaint.setTextSize(getTextSize() * 0.6f);
        eolPaint.setTypeface(Typeface.DEFAULT_BOLD);
        int digits = Math.max(3, String.valueOf(lineCount).length());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < digits; i++) sb.append('9');
        gutterW = lineNumbers ? (int) numPaint.measureText(sb.toString()) + 2 * pad : 0;
        // rechts/unten Platz für die Scrollbars, damit sie keinen Text verdecken
        setPadding(gutterW + pad, pad, pad + barW, pad + (hScroll ? barW : 0));
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        Layout l = getLayout();
        if (l == null) return;
        int top = getScrollY(), bottom = top + getHeight();
        float left = getScrollX();
        int pt = getTotalPaddingTop();
        int first = l.getLineForVertical(Math.max(0, top - pt)), last = l.getLineForVertical(bottom - pt);
        CharSequence t = getText();
        if (showSpecial) drawSpecial(c, l, t, first, last, pt);
        if (lineNumbers) {
            c.drawRect(left, top, left + gutterW, bottom, gutterPaint);
            for (int i = first; i <= last && i < l.getLineCount(); i++) {
                int start = l.getLineStart(i);
                if (start > 0 && start <= t.length() && t.charAt(start - 1) != '\n') continue; // umgebrochene Fortsetzung
                String s = String.valueOf(lineOf(start) + 1);
                c.drawText(s, left + gutterW - pad - numPaint.measureText(s), l.getLineBaseline(i) + pt, numPaint);
            }
        }
        drawBars(c);
    }

    // ---------------------------------------------------------------- Scrollbars

    @Override
    public void setHorizontallyScrolling(boolean h) {
        super.setHorizontallyScrolling(h);
        if (!ready) return;
        hScroll = h;
        updateGutter();
    }

    private int maxScrollY() {
        Layout l = getLayout();
        if (l == null) return 0;
        return Math.max(0, l.getHeight() + getTotalPaddingTop() + getTotalPaddingBottom() - getHeight());
    }

    /** Rechter Rand der breitesten sichtbaren Zeile - genauso begrenzt Android selbst das waagerechte Scrollen
     *  (android.text.method.Touch). Zwischengespeichert, weil eine sehr lange Zeile teuer zu vermessen ist. */
    private int contentRight() {
        Layout l = getLayout();
        if (l == null || !hScroll) return 0;
        int pt = getTotalPaddingTop();
        int first = l.getLineForVertical(Math.max(0, getScrollY() - pt));
        int last = l.getLineForVertical(getScrollY() + getHeight() - pt);
        if (l != cLayout || textVersion != cVer || first != cFirst || last != cLast) {
            float r = 0;
            for (int i = first; i <= last && i < l.getLineCount(); i++) r = Math.max(r, l.getLineRight(i));
            cLayout = l;
            cVer = textVersion;
            cFirst = first;
            cLast = last;
            cRight = (int) Math.ceil(r);
        }
        return cRight;
    }

    private int maxScrollX() {
        if (!hScroll) return 0;
        return Math.max(0, contentRight() - (getWidth() - getTotalPaddingLeft() - getTotalPaddingRight()));
    }

    /** Länge der senkrechten Spur (unten Platz für die waagerechte, falls sichtbar). */
    private int vTrack(int maxX) {
        return getHeight() - (maxX > 0 ? barW : 0);
    }

    /** Griff: {Anfang, Länge} innerhalb der Spur. */
    private float[] thumb(int track, int view, int max, int pos) {
        float len = Math.min(track, Math.max(thumbMin, (float) track * view / (view + max)));
        float start = max > 0 ? (track - len) * Math.max(0, Math.min(pos, max)) / max : 0;
        return new float[]{start, len};
    }

    /** Senkrecht immer (Spur; Griff sobald es etwas zu scrollen gibt), waagerecht nur ohne Umbruch und nur
     *  wenn eine sichtbare Zeile breiter als das Fenster ist. */
    private void drawBars(Canvas c) {
        int sx = getScrollX(), sy = getScrollY(), w = getWidth(), h = getHeight();
        int maxY = maxScrollY(), maxX = maxScrollX();
        int inset = barW / 5;
        float r = barW / 2f;
        int vt = vTrack(maxX);
        c.drawRect(sx + w - barW, sy, sx + w, sy + vt, trackPaint);
        if (maxY > 0) {
            float[] t = thumb(vt, h, maxY, sy);
            boolean act = drag == 1;
            c.drawRoundRect(sx + w - barW + (act ? 0 : inset), sy + t[0], sx + w - (act ? 0 : inset), sy + t[0] + t[1],
                    r, r, act ? thumbActivePaint : thumbPaint);
        }
        if (maxX > 0) {
            int ht = w - barW;
            c.drawRect(sx, sy + h - barW, sx + ht, sy + h, trackPaint);
            float[] t = thumb(ht, w, maxX, sx);
            boolean act = drag == 2;
            c.drawRoundRect(sx + t[0], sy + h - barW + (act ? 0 : inset), sx + t[0] + t[1], sy + h - (act ? 0 : inset),
                    r, r, act ? thumbActivePaint : thumbPaint);
        }
    }

    /** Welche Leiste liegt unter dem Zeiger? Maus/Stift: ganze Leiste (Klick in die Spur springt dorthin).
     *  Finger: nur der Griff (etwas großzügiger), damit Text am rechten/unteren Rand antippbar bleibt. */
    private int barAt(MotionEvent ev) {
        boolean finger = ev.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER;
        float x = ev.getX(), y = ev.getY();
        int w = getWidth(), h = getHeight(), maxY = maxScrollY(), maxX = maxScrollX();
        int vt = vTrack(maxX);
        if (maxY > 0 && y < vt && x >= w - (finger ? hitFinger : barW)) {
            if (!finger) return 1;
            float[] t = thumb(vt, h, maxY, getScrollY());
            if (y >= t[0] - hitThumb && y <= t[0] + t[1] + hitThumb) return 1;
        }
        if (maxX > 0 && x < w - barW && y >= h - (finger ? hitFinger : barW)) {
            if (!finger) return 2;
            float[] t = thumb(w - barW, w, maxX, getScrollX());
            if (x >= t[0] - hitThumb && x <= t[0] + t[1] + hitThumb) return 2;
        }
        return 0;
    }

    private void dragBar(MotionEvent ev) {
        if (drag == 1) {
            int maxX = maxScrollX(), maxY = maxScrollY(), vt = vTrack(maxX);
            float[] t = thumb(vt, getHeight(), maxY, getScrollY());
            float room = vt - t[1];
            int y = room > 0 ? Math.round((ev.getY() - grab) / room * maxY) : 0;
            scrollTo(Math.min(getScrollX(), maxX), Math.max(0, Math.min(y, maxY)));
        } else {
            int maxX = maxScrollX(), w = getWidth();
            float[] t = thumb(w - barW, w, maxX, getScrollX());
            float room = w - barW - t[1];
            int x = room > 0 ? Math.round((ev.getX() - grab) / room * maxX) : 0;
            scrollTo(Math.max(0, Math.min(x, maxX)), getScrollY());
        }
    }

    // ---------------------------------------------------------------- Schwung (Fling)

    private void stopFling() {
        if (fling != null) fling.forceFinished(true);
    }

    private void startFling(float vx, float vy) {
        if (!hScroll || Math.abs(vx) < Math.abs(vy) / 2) vx = 0; // überwiegend senkrecht -> nur senkrecht
        if (Math.abs(vy) < Math.abs(vx) / 2) vy = 0;
        if (Math.hypot(vx, vy) < minFling) return;
        flingX = vx != 0;
        flingY = vy != 0;
        // waagerechte Grenze hängt von den sichtbaren Zeilen ab -> großzügig, je Bild in computeScroll begrenzt
        fling.fling(getScrollX(), getScrollY(), Math.round(-vx), Math.round(-vy),
                0, flingX ? Integer.MAX_VALUE / 4 : getScrollX(), 0, maxScrollY());
        postInvalidateOnAnimation();
    }

    @Override
    public void computeScroll() {
        if (fling != null && !fling.isFinished() && fling.computeScrollOffset()) {
            int rx = fling.getCurrX(), ry = fling.getCurrY();
            int maxY = maxScrollY();
            int y = Math.max(0, Math.min(ry, maxY));
            int x = Math.max(0, Math.min(rx, maxScrollX()));
            scrollTo(x, y);
            if (listener != null) listener.onFingerScroll(this);
            boolean yDone = !flingY || ry != y || y == 0 || y == maxY;
            boolean xDone = !flingX || rx != x;
            if (yDone && xDone) fling.forceFinished(true);
            else postInvalidateOnAnimation();
            return;
        }
        super.computeScroll();
    }

    /** Leerzeichen ·, Tab →, Zeilenende CRLF/LF/CR - nur sichtbarer Bereich, sehr lange Zeilen begrenzt. */
    private void drawSpecial(Canvas c, Layout l, CharSequence t, int first, int last, int pt) {
        int pl = getTotalPaddingLeft();
        float viewL = getScrollX() - pl, viewR = getScrollX() + getWidth() - pl;
        float dotW = wsPaint.measureText("·"), spaceW = getPaint().measureText(" ");
        Paint.FontMetrics fm = eolPaint.getFontMetrics();
        for (int i = first; i <= last && i < l.getLineCount(); i++) {
            int start = l.getLineStart(i), end = l.getLineEnd(i);
            float base = l.getLineBaseline(i) + pt;
            int from = start, to = end;
            if (end - start > 2000) { // lange Zeile ohne Umbruch: nur den sichtbaren Ausschnitt
                from = Math.max(start, l.getOffsetForHorizontal(i, viewL) - 1);
                to = Math.min(end, l.getOffsetForHorizontal(i, viewR) + 1);
            }
            int drawn = 0;
            for (int j = from; j < to && j < t.length() && drawn < 400; j++) {
                char ch = t.charAt(j);
                if (ch == ' ') {
                    float x = l.getPrimaryHorizontal(j) + pl + (spaceW - dotW) / 2;
                    c.drawText("·", x, base, wsPaint);
                    drawn++;
                } else if (ch == '\t') {
                    c.drawText("→", l.getPrimaryHorizontal(j) + pl, base, wsPaint);
                    drawn++;
                } else if (ch == '\n') {
                    float x = l.getPrimaryHorizontal(j) + pl + spaceW * 0.3f;
                    float w = eolPaint.measureText(eolLabel), h = fm.descent - fm.ascent;
                    float yTop = base + fm.ascent - h * 0.15f;
                    Paint.Style st = eolPaint.getStyle();
                    eolPaint.setStyle(Paint.Style.STROKE);
                    eolPaint.setStrokeWidth(Math.max(1f, getTextSize() / 16f));
                    c.drawRoundRect(x, yTop, x + w + h * 0.6f, base + fm.descent + h * 0.15f, h * 0.25f, h * 0.25f, eolPaint);
                    eolPaint.setStyle(st);
                    c.drawText(eolLabel, x + h * 0.3f, base, eolPaint);
                    drawn++;
                }
            }
        }
    }

    private float downX, downY;
    /** Strg gedrückt (Tastatur am Tablet) - Maus-Events tragen es im MetaState, Finger-Tipps nicht immer. */
    private boolean ctrlKey;
    /** Strg+Klick auf einen Link: Geste gehört uns bis zum Loslassen, dann öffnen. */
    private String linkDown;

    private boolean ctrl(MotionEvent ev) {
        return ctrlKey || (ev.getMetaState() & KeyEvent.META_CTRL_ON) != 0;
    }

    /** Link genau unter dem Punkt (nicht rechts neben dem Zeilenende) - sonst null. */
    private String linkAtPoint(float x, float y) {
        Layout l = getLayout();
        Editable t = getText();
        if (l == null || t == null) return null;
        int line = l.getLineForVertical((int) y - getTotalPaddingTop() + getScrollY());
        float lx = x - getTotalPaddingLeft() + getScrollX();
        if (lx < l.getLineLeft(line) || lx > l.getLineRight(line)) return null;
        int off = l.getOffsetForHorizontal(line, lx);
        return Links.at(t, off, off);
    }

    @Override
    public android.view.PointerIcon onResolvePointerIcon(MotionEvent ev, int pointerIndex) {
        if (ctrl(ev) && linkAtPoint(ev.getX(pointerIndex), ev.getY(pointerIndex)) != null)
            return android.view.PointerIcon.getSystemIcon(getContext(), android.view.PointerIcon.TYPE_HAND);
        return super.onResolvePointerIcon(ev, pointerIndex);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int a = ev.getActionMasked();
        // Strg+Klick/-Tipp auf einen Link: kein Cursor setzen, kein Markieren, beim Loslassen öffnen
        if (a == MotionEvent.ACTION_DOWN && ctrl(ev) && barAt(ev) == 0) linkDown = linkAtPoint(ev.getX(), ev.getY());
        if (linkDown != null) {
            if (a == MotionEvent.ACTION_UP && listener != null) listener.onLinkClick(this, linkDown);
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) linkDown = null;
            return true;
        }
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(ev);
        if (a == MotionEvent.ACTION_DOWN) {
            boolean wasFlinging = !fling.isFinished();
            stopFling();
            multiTouch = false;
            drag = barAt(ev);
            // Tipp in einen laufenden Schwung hält nur an (kein Cursor, keine Tastatur), Weiterziehen scrollt
            if (drag == 0 && wasFlinging && ev.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) drag = 3;
            if (drag == 1 || drag == 2) {
                int maxX = maxScrollX();
                float[] t = drag == 1 ? thumb(vTrack(maxX), getHeight(), maxScrollY(), getScrollY())
                        : thumb(getWidth() - barW, getWidth(), maxX, getScrollX());
                float p = drag == 1 ? ev.getY() : ev.getX();
                grab = p >= t[0] && p <= t[0] + t[1] ? p - t[0] : t[1] / 2; // neben dem Griff: dorthin springen
                dragBar(ev);
                invalidate();
            }
            lastX = ev.getX();
            lastY = ev.getY();
            downSX = getScrollX();
            downSY = getScrollY();
            downSelS = getSelectionStart();
            downSelE = getSelectionEnd();
        }
        if (a == MotionEvent.ACTION_POINTER_DOWN) multiTouch = true;
        if (drag != 0) {
            if (a == MotionEvent.ACTION_MOVE) {
                if (drag == 3) {
                    int nx = Math.max(0, Math.min(getScrollX() + Math.round(lastX - ev.getX()), maxScrollX()));
                    scrollTo(nx, Math.max(0, Math.min(getScrollY() + Math.round(lastY - ev.getY()), maxScrollY())));
                    lastX = ev.getX();
                    lastY = ev.getY();
                    if (listener != null) listener.onFingerScroll(this);
                } else dragBar(ev);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                if (drag == 3 && a == MotionEvent.ACTION_UP && !multiTouch) {
                    velocity.computeCurrentVelocity(1000, maxFling);
                    startFling(velocity.getXVelocity(), velocity.getYVelocity());
                }
                drag = 0;
                releaseVt();
                invalidate();
            }
            return true;
        }
        boolean r = super.onTouchEvent(ev);
        if (a == MotionEvent.ACTION_MOVE && listener != null && ev.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
                && (getScrollX() != downSX || getScrollY() != downSY)) listener.onFingerScroll(this);
        if (a == MotionEvent.ACTION_DOWN) {
            downX = ev.getX();
            downY = ev.getY();
        } else if (a == MotionEvent.ACTION_UP && ev.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER && !multiTouch
                && (getScrollX() != downSX || getScrollY() != downSY)
                && getSelectionStart() == downSelS && getSelectionEnd() == downSelE) {
            // Finger hat gescrollt (nicht markiert) -> mit Schwung auslaufen lassen
            velocity.computeCurrentVelocity(1000, maxFling);
            startFling(velocity.getXVelocity(), velocity.getYVelocity());
        }
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) releaseVt();
        if (a == MotionEvent.ACTION_UP && listener != null
                && (showSpecial || emojiCodes)) {
            float slop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
            if (Math.abs(ev.getX() - downX) < slop && Math.abs(ev.getY() - downY) < slop) {
                int off = getOffsetForPosition(ev.getX(), ev.getY());
                Editable t = getText();
                if (off >= 0 && t != null) {
                    // Treffer: Kästchen, in dem bzw. direkt vor dem der Tipp liegt
                    for (CodeSpan sp : t.getSpans(Math.max(0, off - 1), Math.min(t.length(), off + 1), CodeSpan.class)) {
                        int s = t.getSpanStart(sp), e = t.getSpanEnd(sp);
                        Layout l = getLayout();
                        if (l == null) break;
                        int line = l.getLineForOffset(s);
                        float x = ev.getX() - getTotalPaddingLeft() + getScrollX();
                        float x0 = l.getPrimaryHorizontal(s), x1 = e < l.getLineEnd(line) ? l.getPrimaryHorizontal(e) : l.getLineRight(line);
                        if (x >= Math.min(x0, x1) && x <= Math.max(x0, x1)) {
                            listener.onCodeTap(this, s, e);
                            break;
                        }
                    }
                }
            }
        }
        return r;
    }

    private void releaseVt() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }

    @Override
    protected void onSelectionChanged(int selStart, int selEnd) {
        super.onSelectionChanged(selStart, selEnd);
        if (drag == 0) stopFling();
        if (listener != null) listener.onCursorChanged(this);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_CTRL_LEFT || keyCode == KeyEvent.KEYCODE_CTRL_RIGHT) ctrlKey = false;
        return super.onKeyUp(keyCode, e);
    }

    @Override
    protected void onFocusChanged(boolean focused, int direction, android.graphics.Rect previous) {
        super.onFocusChanged(focused, direction, previous);
        if (!focused) ctrlKey = false; // Strg-Loslassen woanders nicht verpassen
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_CTRL_LEFT || keyCode == KeyEvent.KEYCODE_CTRL_RIGHT) ctrlKey = true;
        if (keyCode == KeyEvent.KEYCODE_TAB && !e.isCtrlPressed() && !e.isAltPressed() && !e.isShiftPressed() && getKeyListener() != null) {
            int s = Math.max(0, Math.min(getSelectionStart(), getSelectionEnd()));
            int en = Math.max(getSelectionStart(), getSelectionEnd());
            getText().replace(s, Math.max(s, en), "\t");
            return true;
        }
        return super.onKeyDown(keyCode, e);
    }
}
