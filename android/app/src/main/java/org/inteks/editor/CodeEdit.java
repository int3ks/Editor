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
import android.text.style.ReplacementSpan;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

/**
 * Textfeld des Editors: Festbreitenschrift, Zeilennummern-Spalte links (logische Zeilen, auch bei Umbruch),
 * Tab-Taste fügt ein Tabzeichen ein, meldet Cursorwechsel für die Statuszeile.
 */
public class CodeEdit extends EditText {

    public interface Listener {
        void onCursorChanged(CodeEdit e);

        /** Tipp auf ein U+XXXX-Kästchen (Bereich des Zeichens). */
        default void onCodeTap(CodeEdit e, int start, int end) {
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

    public CodeEdit(Context c) {
        super(c);
        pad = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 6, getResources().getDisplayMetrics());
        setTypeface(Typeface.MONOSPACE);
        numPaint.setTypeface(Typeface.MONOSPACE);
        setGravity(Gravity.TOP | Gravity.START);
        setBackground(null);
        setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        setHorizontallyScrolling(true);
        setVerticalScrollBarEnabled(true);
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
                changeStart = changeEnd = -1;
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
        setPadding(gutterW + pad, pad, pad, pad);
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
        if (!lineNumbers) return;
        c.drawRect(left, top, left + gutterW, bottom, gutterPaint);
        for (int i = first; i <= last && i < l.getLineCount(); i++) {
            int start = l.getLineStart(i);
            if (start > 0 && start <= t.length() && t.charAt(start - 1) != '\n') continue; // umgebrochene Fortsetzung
            String s = String.valueOf(lineOf(start) + 1);
            c.drawText(s, left + gutterW - pad - numPaint.measureText(s), l.getLineBaseline(i) + pt, numPaint);
        }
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

    @Override
    public boolean onTouchEvent(android.view.MotionEvent ev) {
        boolean r = super.onTouchEvent(ev);
        if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
            downX = ev.getX();
            downY = ev.getY();
        } else if (ev.getActionMasked() == android.view.MotionEvent.ACTION_UP && listener != null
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

    @Override
    protected void onSelectionChanged(int selStart, int selEnd) {
        super.onSelectionChanged(selStart, selEnd);
        if (listener != null) listener.onCursorChanged(this);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_TAB && !e.isCtrlPressed() && !e.isAltPressed() && !e.isShiftPressed() && getKeyListener() != null) {
            int s = Math.max(0, Math.min(getSelectionStart(), getSelectionEnd()));
            int en = Math.max(getSelectionStart(), getSelectionEnd());
            getText().replace(s, Math.max(s, en), "\t");
            return true;
        }
        return super.onKeyDown(keyCode, e);
    }
}
