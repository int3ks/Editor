package org.inteks.editor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.Layout;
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
    }

    Listener listener;
    private final Paint numPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gutterPaint = new Paint();
    private boolean lineNumbers = true;
    private int[] lineStarts = {0};
    private int lineCount = 1;
    private int gutterW;
    private final int pad;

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
            }

            public void afterTextChanged(Editable s) {
                recomputeLines();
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
        invalidate();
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
        if (!lineNumbers || l == null) return;
        int top = getScrollY(), bottom = top + getHeight();
        float left = getScrollX();
        c.drawRect(left, top, left + gutterW, bottom, gutterPaint);
        int pt = getTotalPaddingTop();
        int first = l.getLineForVertical(Math.max(0, top - pt)), last = l.getLineForVertical(bottom - pt);
        CharSequence t = getText();
        for (int i = first; i <= last && i < l.getLineCount(); i++) {
            int start = l.getLineStart(i);
            if (start > 0 && start <= t.length() && t.charAt(start - 1) != '\n') continue; // umgebrochene Fortsetzung
            String s = String.valueOf(lineOf(start) + 1);
            c.drawText(s, left + gutterW - pad - numPaint.measureText(s), l.getLineBaseline(i) + pt, numPaint);
        }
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
