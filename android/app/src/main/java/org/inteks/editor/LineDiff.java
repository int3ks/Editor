package org.inteks.editor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/**
 * Zeilenvergleich (Myers) für "Vergleichen"; gleiche Logik wie LineDiff.cs. Ergebnis: Zeilenpaare nebeneinander,
 * gelöschte/eingefügte Blöcke werden Zeile für Zeile gegenübergestellt (beide Seiten = geändert).
 */
final class LineDiff {
    static final int SAME = 0, CHANGED = 1, DELETED = 2, INSERTED = 3;
    static final int MAX_DIFFS = 3000;

    private LineDiff() {
    }

    /** left/right = Zeilenindex ab 0, -1 = auf dieser Seite keine Zeile. */
    static final class Row {
        final int left, right, kind;

        Row(int left, int right, int kind) {
            this.left = left;
            this.right = right;
            this.kind = kind;
        }
    }

    /** null = mehr als MAX_DIFFS Unterschiede (zu verschieden). */
    static List<Row> compare(String[] a, String[] b) {
        HashMap<String, Integer> ids = new HashMap<>();
        int[] x = ids(a, ids), y = ids(b, ids);
        List<int[]> ops = myers(x, y);
        if (ops == null) return null;
        List<Row> rows = new ArrayList<>();
        List<Integer> del = new ArrayList<>(), ins = new ArrayList<>();
        for (int[] op : ops) {
            if (op[0] == SAME) {
                flush(rows, del, ins);
                rows.add(new Row(op[1], op[2], SAME));
            } else if (op[0] == DELETED) del.add(op[1]);
            else ins.add(op[2]);
        }
        flush(rows, del, ins);
        return rows;
    }

    private static void flush(List<Row> rows, List<Integer> del, List<Integer> ins) {
        int n = Math.max(del.size(), ins.size());
        for (int i = 0; i < n; i++) {
            int l = i < del.size() ? del.get(i) : -1, r = i < ins.size() ? ins.get(i) : -1;
            rows.add(new Row(l, r, l >= 0 && r >= 0 ? CHANGED : l >= 0 ? DELETED : INSERTED));
        }
        del.clear();
        ins.clear();
    }

    private static int[] ids(String[] lines, HashMap<String, Integer> ids) {
        int[] r = new int[lines.length];
        for (int i = 0; i < lines.length; i++) {
            Integer id = ids.get(lines[i]);
            if (id == null) {
                id = ids.size();
                ids.put(lines[i], id);
            }
            r[i] = id;
        }
        return r;
    }

    /** Ops {art, indexA, indexB}. */
    private static List<int[]> myers(int[] a, int[] b) {
        int n = a.length, m = b.length, max = n + m, off = max + 1;
        int[] v = new int[2 * max + 3];
        List<int[]> trace = new ArrayList<>(); // trace[d] = V[-d..d] zu Beginn von Schritt d
        int dEnd = -1;
        for (int d = 0; d <= max && dEnd < 0; d++) {
            if (d > MAX_DIFFS) return null;
            int[] snap = new int[2 * d + 1];
            System.arraycopy(v, off - d, snap, 0, 2 * d + 1);
            trace.add(snap);
            for (int k = -d; k <= d; k += 2) {
                int px = k == -d || (k != d && v[off + k - 1] < v[off + k + 1]) ? v[off + k + 1] : v[off + k - 1] + 1;
                int py = px - k;
                while (px < n && py < m && a[px] == b[py]) {
                    px++;
                    py++;
                }
                v[off + k] = px;
                if (px >= n && py >= m) {
                    dEnd = d;
                    break;
                }
            }
        }
        List<int[]> ops = new ArrayList<>();
        int cx = n, cy = m;
        for (int d = dEnd; d > 0; d--) {
            int[] t = trace.get(d);
            int k = cx - cy;
            int prevK = k == -d || (k != d && t[k - 1 + d] < t[k + 1 + d]) ? k + 1 : k - 1;
            int prevX = t[prevK + d], prevY = prevX - prevK;
            while (cx > prevX && cy > prevY) {
                cx--;
                cy--;
                ops.add(new int[]{SAME, cx, cy});
            }
            if (cx == prevX) ops.add(new int[]{INSERTED, -1, prevY});
            else ops.add(new int[]{DELETED, prevX, -1});
            cx = prevX;
            cy = prevY;
        }
        while (cx > 0 && cy > 0) {
            cx--;
            cy--;
            ops.add(new int[]{SAME, cx, cy});
        }
        Collections.reverse(ops);
        return ops;
    }
}
