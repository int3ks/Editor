package org.inteks.editor;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Links im Text erkennen: http(s)://… und www.… (bekommt https:// davor). Satzzeichen am Ende gehören nicht dazu,
 * eine schließende Klammer nur, wenn sie zu einer öffnenden in der URL passt (Wikipedia-Links).
 * Gleiche Regeln wie Links.cs in der Windows-App.
 */
final class Links {

    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?://|www\\.)[^\\s<>\"'`]+");
    /** Texte darüber nicht unterstreichen (wie bei den Kommentaren). */
    static final int MAX = 2_000_000;

    private Links() {
    }

    /** Ende der URL ohne Satzzeichen bzw. überzählige Klammern. */
    private static int trimEnd(CharSequence t, int start, int end) {
        while (end > start) {
            char c = t.charAt(end - 1);
            if (".,;:!?'\"".indexOf(c) >= 0) { end--; continue; }
            if (c == ')' || c == ']' || c == '}') {
                char open = c == ')' ? '(' : c == ']' ? '[' : '{';
                int bal = 0;
                for (int i = start; i < end; i++) {
                    char x = t.charAt(i);
                    if (x == open) bal++;
                    else if (x == c) bal--;
                }
                if (bal < 0) { end--; continue; }
            }
            break;
        }
        return end;
    }

    /** Alle Links: [n, s0, e0, s1, e1, …] mit n = belegte Länge (wie Comments.scan). */
    static int[] scan(CharSequence t) {
        int[] r = new int[33];
        r[0] = 1;
        Matcher m = URL.matcher(t);
        while (m.find()) {
            int e = trimEnd(t, m.start(), m.end());
            if (e - m.start() < 5) continue;
            if (r[0] + 2 > r.length) r = java.util.Arrays.copyOf(r, r.length * 2);
            r[r[0]++] = m.start();
            r[r[0]++] = e;
        }
        return r;
    }

    /**
     * URL, in der die Markierung a..b (oder der Cursor a == b) liegt - sonst null. Auch eine Teilmarkierung
     * (Langtippen markiert nur ein Wort) liefert die ganze URL. Gesucht wird nur in der Zeile der Markierung.
     */
    static String at(CharSequence t, int a, int b) {
        if (t == null || a < 0 || b < a || b > t.length()) return null;
        int ls = a, le = b;
        while (ls > 0 && t.charAt(ls - 1) != '\n' && t.charAt(ls - 1) != '\r') ls--;
        while (le < t.length() && t.charAt(le) != '\n' && t.charAt(le) != '\r') le++;
        if (le - ls > 100_000) return null;
        CharSequence line = t.subSequence(ls, le);
        Matcher m = URL.matcher(line);
        while (m.find()) {
            int s = ls + m.start(), e = ls + trimEnd(line, m.start(), m.end());
            if (s <= a && b <= e && e > s) return normalize(t.subSequence(s, e).toString());
            if (s > b) break;
        }
        return null;
    }

    private static String normalize(String url) {
        return url.regionMatches(true, 0, "www.", 0, 4) ? "https://" + url : url;
    }
}
