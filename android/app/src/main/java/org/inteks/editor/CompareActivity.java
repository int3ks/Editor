package org.inteks.editor;

import android.app.Activity;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Zwei Tabs nebeneinander vergleichen (nur ansehen): geänderte Zeilen gelb, gelöschte rot, neue grün. */
public class CompareActivity extends Activity {
    // vom Editor vor dem Start gesetzt (Text kann für Intent-Extras zu groß sein)
    static String leftName, leftText, rightName, rightText;
    static boolean dark = true;
    static float fontSp = 14f;

    private String[] a, b;
    private final List<LineDiff.Row> all = new ArrayList<>();
    private List<LineDiff.Row> shown = all;
    private int cBg, cText, cNr, cChg, cDel, cIns, cNone, nrWidth;
    private ListView list;
    private BaseAdapter adapter;

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (leftText == null || rightText == null) {
            finish();
            return;
        }
        cBg = dark ? 0xFF1E1E1E : 0xFFFFFFFF;
        cText = dark ? 0xFFDCDCDC : 0xFF000000;
        cNr = 0xFF858585;
        cChg = dark ? 0xFF4B4218 : 0xFFFFF3C4;
        cDel = dark ? 0xFF5A1E1E : 0xFFFFD7D7;
        cIns = dark ? 0xFF1E4620 : 0xFFD4F5D4;
        cNone = dark ? 0xFF2A2A2A : 0xFFEEEEEE;
        int cBar = 0xFF2D2D30, cBarText = 0xFFE0E0E0;
        getWindow().setStatusBarColor(cBar);
        getWindow().setNavigationBarColor(cBar);

        a = norm(leftText).split("\n", -1);
        b = norm(rightText).split("\n", -1);
        List<LineDiff.Row> rows = LineDiff.compare(a, b);
        int diffs = 0;
        if (rows != null) {
            all.addAll(rows);
            for (LineDiff.Row r : rows) if (r.kind != LineDiff.SAME) diffs++;
        }
        Paint p = new Paint();
        p.setTypeface(Typeface.MONOSPACE);
        p.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSp, getResources().getDisplayMetrics()));
        nrWidth = (int) (p.measureText("0") * String.valueOf(Math.max(a.length, b.length)).length()) + dp(10);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(cBar);
        TextView title = new TextView(this);
        title.setTextColor(cBarText);
        title.setTextSize(13);
        title.setPadding(dp(10), dp(8), dp(10), dp(8));
        title.setText(rows == null ? getString(R.string.ed_compare_too_many)
                : leftName + "  ↔  " + rightName + "   (" + (diffs == 0 ? getString(R.string.ed_compare_none)
                : (diffs == 1 ? getString(R.string.ed_compare_one) : getString(R.string.ed_compare_count, diffs))) + ")");
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final TextView only = new TextView(this);
        only.setTextColor(cBarText);
        only.setTextSize(13);
        only.setPadding(dp(10), dp(8), dp(10), dp(8));
        only.setText("☐ " + getString(R.string.ed_compare_only));
        only.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean on = shown == all;
                if (on) {
                    shown = new ArrayList<>();
                    for (LineDiff.Row r : all) if (r.kind != LineDiff.SAME) shown.add(r);
                } else shown = all;
                only.setText((on ? "☑ " : "☐ ") + getString(R.string.ed_compare_only));
                adapter.notifyDataSetChanged();
                list.setSelection(0);
            }
        });
        bar.addView(only);
        TextView close = new TextView(this);
        close.setText("✕");
        close.setTextColor(0xFF9A9A9A);
        close.setTextSize(15);
        close.setPadding(dp(12), dp(8), dp(12), dp(8));
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(close);
        root.addView(bar);

        list = new ListView(this);
        list.setBackgroundColor(cBg);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        adapter = new BaseAdapter() {
            public int getCount() {
                return shown.size();
            }

            public Object getItem(int i) {
                return shown.get(i);
            }

            public long getItemId(int i) {
                return i;
            }

            public View getView(int i, View v, ViewGroup parent) {
                if (v == null) v = row();
                LineDiff.Row r = shown.get(i);
                LinearLayout l = (LinearLayout) v;
                int lb = r.kind == LineDiff.SAME ? cBg : r.kind == LineDiff.INSERTED ? cNone : r.kind == LineDiff.DELETED ? cDel : cChg;
                int rb = r.kind == LineDiff.SAME ? cBg : r.kind == LineDiff.DELETED ? cNone : r.kind == LineDiff.INSERTED ? cIns : cChg;
                cell(l, 0, r.left >= 0 ? String.valueOf(r.left + 1) : "", lb);
                cell(l, 1, r.left >= 0 ? a[r.left] : "", lb);
                cell(l, 2, r.right >= 0 ? String.valueOf(r.right + 1) : "", rb);
                cell(l, 3, r.right >= 0 ? b[r.right] : "", rb);
                return v;
            }
        };
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
    }

    private static String norm(String t) {
        return t.replace("\r\n", "\n").replace('\r', '\n');
    }

    private View row() {
        LinearLayout l = new LinearLayout(this);
        for (int k = 0; k < 4; k++) {
            TextView t = new TextView(this);
            t.setTypeface(Typeface.MONOSPACE);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSp);
            boolean nr = k % 2 == 0;
            t.setTextColor(nr ? cNr : cText);
            if (nr) {
                t.setGravity(Gravity.END);
                t.setPadding(0, 0, dp(5), 0);
                l.addView(t, new LinearLayout.LayoutParams(nrWidth, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                t.setPadding(dp(2), 0, dp(6), 0);
                l.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            }
        }
        return l;
    }

    private static void cell(LinearLayout l, int i, String text, int bg) {
        TextView t = (TextView) l.getChildAt(i);
        t.setText(text);
        t.setBackgroundColor(bg);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (isFinishing()) leftText = rightText = null;
    }
}
