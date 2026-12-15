using System;
using System.Text.RegularExpressions;

namespace InteksEditor
{
    /// <summary>
    /// Link unter Markierung/Cursor für „Link öffnen“ im Rechtsklick-Menü: http(s)://… und www.… (bekommt https://).
    /// Satzzeichen am Ende gehören nicht dazu, eine schließende Klammer nur, wenn sie zu einer öffnenden passt.
    /// Gleiche Regeln wie Links.java in der Android-App. Unterstreichen und Strg+Klick macht AvalonEdit selbst
    /// (eigenes Muster - in Randfällen minimal anders, bewusst so gelassen).
    /// </summary>
    static class Links
    {
        static readonly Regex Url = new Regex(@"\b(?:https?://|www\.)[^\s<>""'`]+", RegexOptions.IgnoreCase | RegexOptions.Compiled);

        static int TrimEnd(string t, int start, int end)
        {
            while (end > start)
            {
                char c = t[end - 1];
                if (".,;:!?'\"".IndexOf(c) >= 0) { end--; continue; }
                if (c == ')' || c == ']' || c == '}')
                {
                    char open = c == ')' ? '(' : c == ']' ? '[' : '{';
                    int bal = 0;
                    for (int i = start; i < end; i++) { if (t[i] == open) bal++; else if (t[i] == c) bal--; }
                    if (bal < 0) { end--; continue; }
                }
                break;
            }
            return end;
        }

        /// <summary>URL, in der line[a..b] liegt (auch Teilmarkierung oder nur Cursor) - sonst null.</summary>
        public static string At(string line, int a, int b)
        {
            if (line == null || a < 0 || b < a || b > line.Length) return null;
            foreach (Match m in Url.Matches(line))
            {
                int s = m.Index, e = TrimEnd(line, m.Index, m.Index + m.Length);
                if (s <= a && b <= e && e > s)
                {
                    string url = line.Substring(s, e - s);
                    return url.StartsWith("www.", StringComparison.OrdinalIgnoreCase) ? "https://" + url : url;
                }
                if (s > b) break;
            }
            return null;
        }
    }
}
