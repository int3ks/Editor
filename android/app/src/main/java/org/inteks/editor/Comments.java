package org.inteks.editor;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Kommentare finden (zum Ausgrauen), sonst keine Syntaxfarben. Sprache nach Dateiendung, gleiche Tabelle und Regeln
 * wie Comments.cs (Windows): Strings werden übersprungen ("http://…" ist kein Kommentar); ' beginnt nur dann einen
 * String, wenn davor kein Buchstabe/keine Ziffer steht (Apostroph wie in "Tom's"); # zählt nur am Zeilenanfang oder
 * nach Leerraum.
 */
final class Comments {
    private Comments() {
    }

    static final int GRAY = 0xFF808080;

    static final class Style {
        String[] line = {};       // Zeilenkommentar, überall (außerhalb von Strings)
        String[] hashLike = {};   // Zeilenkommentar nur am Zeilenanfang oder nach Leerraum
        String[] lineStart = {};  // Zeilenkommentar nur am Zeilenanfang (Leerraum davor erlaubt)
        String[][] block = {};
        boolean strings = true, backtick, rem;
    }

    private static Style style(String[] line, String[] hashLike, String[] lineStart, String[][] block, boolean strings) {
        Style s = new Style();
        s.line = line;
        s.hashLike = hashLike;
        s.lineStart = lineStart;
        s.block = block;
        s.strings = strings;
        return s;
    }

    private static final String[] NONE = {};
    private static final Map<String, Style> BY_EXT = new HashMap<>();

    private static void map(Style st, String... exts) {
        for (String e : exts) BY_EXT.put("." + e, st);
    }

    static {
        Style c = style(new String[]{"//"}, NONE, NONE, new String[][]{{"/*", "*/"}}, true);
        c.backtick = true;
        map(c, "cs", "java", "kt", "kts", "js", "mjs", "cjs", "ts", "jsx", "tsx", "c", "cpp", "cc", "h", "hpp",
                "gradle", "json", "jsonc", "swift", "go", "rs", "dart", "scss", "less", "php");
        map(style(NONE, NONE, NONE, new String[][]{{"/*", "*/"}}, true), "css");
        map(style(NONE, new String[]{"#"}, NONE, new String[0][], true), "py", "sh", "bash", "yaml", "yml", "toml", "rb", "pl", "r");
        map(style(NONE, new String[]{"#"}, NONE, new String[][]{{"<#", "#>"}}, true), "ps1", "psm1", "psd1");
        map(style(new String[]{"--"}, NONE, NONE, new String[][]{{"/*", "*/"}}, true), "sql");
        map(style(NONE, NONE, NONE, new String[][]{{"<!--", "-->"}}, false),
                "xml", "config", "csproj", "props", "targets", "xaml", "html", "htm", "svg", "xsd", "xsl", "resx", "plist");
        map(style(NONE, NONE, new String[]{";", "#"}, new String[0][], false), "ini", "inf", "cfg", "conf", "editorconfig");
        map(style(NONE, NONE, new String[]{"#", "!"}, new String[0][], false), "properties");
        map(style(NONE, NONE, new String[]{"#"}, new String[0][], false), "gitignore", "gitattributes", "env");
        Style bat = style(NONE, NONE, new String[]{"::"}, new String[0][], false);
        bat.rem = true;
        map(bat, "bat", "cmd");
    }

    /** Stil für den Dateinamen, null = keine Färbung (z. B. .txt, Notizen). */
    static Style forName(String name) {
        if (name == null) return null;
        String n = name.toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        return dot < 0 ? null : BY_EXT.get(n.substring(dot));
    }

    private static boolean at(CharSequence t, int i, String s) {
        if (i + s.length() > t.length()) return false;
        for (int k = 0; k < s.length(); k++) if (t.charAt(i + k) != s.charAt(k)) return false;
        return true;
    }

    private static int indexOf(CharSequence t, String s, int from) {
        for (int i = from, n = t.length() - s.length(); i <= n; i++) if (at(t, i, s)) return i;
        return -1;
    }

    private static int lineEnd(CharSequence t, int i) {
        while (i < t.length() && t.charAt(i) != '\n') i++;
        return i;
    }

    private static boolean remAt(CharSequence t, int i) {
        if (i < t.length() && t.charAt(i) == '@') i++;
        if (i + 3 > t.length() || !t.subSequence(i, i + 3).toString().equalsIgnoreCase("rem")) return false;
        return i + 3 == t.length() || Character.isWhitespace(t.charAt(i + 3));
    }

    /** Kommentarbereiche als Paare [start0, end0, start1, end1, …]; out[0] ist die Anzahl der Werte. */
    static int[] scan(CharSequence t, Style st) {
        int[] r = new int[65];
        int cnt = 0;
        int n = t.length();
        boolean blankLine = true; // bisher nur Leerraum in dieser Zeile
        int i = 0;
        outer:
        while (i < n) {
            char c = t.charAt(i);
            if (c == '\n') {
                blankLine = true;
                i++;
                continue;
            }
            int end = -1;
            for (String[] b : st.block)
                if (at(t, i, b[0])) {
                    int e = indexOf(t, b[1], i + b[0].length());
                    end = e < 0 ? n : e + b[1].length();
                    break;
                }
            if (end < 0) for (String l : st.line) if (at(t, i, l)) { end = lineEnd(t, i); break; }
            if (end < 0 && (i == 0 || Character.isWhitespace(t.charAt(i - 1))))
                for (String l : st.hashLike) if (at(t, i, l)) { end = lineEnd(t, i); break; }
            if (end < 0 && blankLine) {
                for (String l : st.lineStart) if (at(t, i, l)) { end = lineEnd(t, i); break; }
                if (end < 0 && st.rem && remAt(t, i)) end = lineEnd(t, i);
            }
            if (end >= 0) {
                if (cnt + 2 >= r.length) r = java.util.Arrays.copyOf(r, r.length * 2);
                r[++cnt] = i;
                r[++cnt] = end;
                blankLine = false;
                i = end;
                continue;
            }
            if (st.strings && (c == '"' || (c == '`' && st.backtick)
                    || (c == '\'' && !(i > 0 && Character.isLetterOrDigit(t.charAt(i - 1)))))) {
                int j = i + 1;
                while (j < n && t.charAt(j) != c && t.charAt(j) != '\n')
                    j += t.charAt(j) == '\\' && j + 1 < n && t.charAt(j + 1) != '\n' ? 2 : 1;
                i = j < n && t.charAt(j) == c ? j + 1 : j;
                blankLine = false;
                continue outer;
            }
            if (!Character.isWhitespace(c)) blankLine = false;
            i++;
        }
        r[0] = cnt;
        return r;
    }
}
