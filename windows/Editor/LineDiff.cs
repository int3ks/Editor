using System;
using System.Collections.Generic;

namespace InteksEditor
{
    /// <summary>
    /// Zeilenvergleich (Myers) für "Vergleichen"; gleiche Logik wie LineDiff.java. Ergebnis: Zeilenpaare nebeneinander,
    /// gelöschte/eingefügte Blöcke werden Zeile für Zeile gegenübergestellt (beide Seiten = geändert).
    /// </summary>
    public static class LineDiff
    {
        public const int Same = 0, Changed = 1, Deleted = 2, Inserted = 3;
        public const int MaxDiffs = 3000;

        public struct Row
        {
            public int Left, Right, Kind; // Zeilenindex ab 0, -1 = auf dieser Seite keine Zeile
        }

        /// <summary>null = mehr als MaxDiffs Unterschiede (zu verschieden).</summary>
        public static List<Row> Compare(string[] a, string[] b)
        {
            var ids = new Dictionary<string, int>();
            int[] x = Ids(a, ids), y = Ids(b, ids);
            var ops = Myers(x, y);
            if (ops == null) return null;
            var rows = new List<Row>();
            var del = new List<int>();
            var ins = new List<int>();
            foreach (var op in ops)
            {
                if (op.Kind == Same)
                {
                    Flush(rows, del, ins);
                    rows.Add(new Row { Left = op.A, Right = op.B, Kind = Same });
                }
                else if (op.Kind == Deleted) del.Add(op.A);
                else ins.Add(op.B);
            }
            Flush(rows, del, ins);
            return rows;
        }

        private static void Flush(List<Row> rows, List<int> del, List<int> ins)
        {
            int n = Math.Max(del.Count, ins.Count);
            for (int i = 0; i < n; i++)
            {
                int l = i < del.Count ? del[i] : -1, r = i < ins.Count ? ins[i] : -1;
                rows.Add(new Row { Left = l, Right = r, Kind = l >= 0 && r >= 0 ? Changed : l >= 0 ? Deleted : Inserted });
            }
            del.Clear();
            ins.Clear();
        }

        private static int[] Ids(string[] lines, Dictionary<string, int> ids)
        {
            var r = new int[lines.Length];
            for (int i = 0; i < lines.Length; i++)
            {
                if (!ids.TryGetValue(lines[i], out int id)) { id = ids.Count; ids[lines[i]] = id; }
                r[i] = id;
            }
            return r;
        }

        private struct Op
        {
            public int Kind, A, B;
        }

        private static List<Op> Myers(int[] a, int[] b)
        {
            int n = a.Length, m = b.Length, max = n + m, off = max + 1;
            var v = new int[2 * max + 3];
            var trace = new List<int[]>(); // trace[d] = V[-d..d] zu Beginn von Schritt d
            int dEnd = -1;
            for (int d = 0; d <= max && dEnd < 0; d++)
            {
                if (d > MaxDiffs) return null;
                var snap = new int[2 * d + 1];
                Array.Copy(v, off - d, snap, 0, 2 * d + 1);
                trace.Add(snap);
                for (int k = -d; k <= d; k += 2)
                {
                    int px = k == -d || (k != d && v[off + k - 1] < v[off + k + 1]) ? v[off + k + 1] : v[off + k - 1] + 1;
                    int py = px - k;
                    while (px < n && py < m && a[px] == b[py]) { px++; py++; }
                    v[off + k] = px;
                    if (px >= n && py >= m) { dEnd = d; break; }
                }
            }
            var ops = new List<Op>();
            int cx = n, cy = m;
            for (int d = dEnd; d > 0; d--)
            {
                int[] t = trace[d];
                int k = cx - cy;
                int prevK = k == -d || (k != d && t[k - 1 + d] < t[k + 1 + d]) ? k + 1 : k - 1;
                int prevX = t[prevK + d], prevY = prevX - prevK;
                while (cx > prevX && cy > prevY) { cx--; cy--; ops.Add(new Op { Kind = Same, A = cx, B = cy }); }
                if (cx == prevX) ops.Add(new Op { Kind = Inserted, A = -1, B = prevY });
                else ops.Add(new Op { Kind = Deleted, A = prevX, B = -1 });
                cx = prevX;
                cy = prevY;
            }
            while (cx > 0 && cy > 0) { cx--; cy--; ops.Add(new Op { Kind = Same, A = cx, B = cy }); }
            ops.Reverse();
            return ops;
        }
    }
}
