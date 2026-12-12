using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.RegularExpressions;
using System.Windows.Media;
using ICSharpCode.AvalonEdit.Highlighting;

namespace InteksEditor
{
    /// <summary>
    /// Kommentare grau, sonst keine Syntaxfarben. Sprache nach Dateiendung, gleiche Tabelle wie Comments.java (Android).
    /// Strings werden übersprungen ("http://…" ist kein Kommentar); ' beginnt nur dann einen String, wenn davor kein
    /// Buchstabe/keine Ziffer steht (sonst Apostroph wie in "Tom's"). # zählt nur am Zeilenanfang oder nach Leerraum.
    /// </summary>
    public static class Comments
    {
        public static readonly Color Gray = Color.FromRgb(0x80, 0x80, 0x80);

        private class Style
        {
            public string[] Line = { };         // Zeilenkommentar, überall (außerhalb von Strings)
            public string[] HashLike = { };     // Zeilenkommentar nur am Zeilenanfang oder nach Leerraum
            public string[] LineStart = { };    // Zeilenkommentar nur am Zeilenanfang (Leerraum davor erlaubt)
            public (string, string)[] Block = { };
            public bool Strings = true;
            public bool Rem;                    // Batch: REM / @REM
        }

        private static readonly Style C = new Style { Line = new[] { "//" }, Block = new[] { ("/*", "*/") } };
        private static readonly Style Css = new Style { Block = new[] { ("/*", "*/") } };
        private static readonly Style Hash = new Style { HashLike = new[] { "#" } };
        private static readonly Style Ps = new Style { HashLike = new[] { "#" }, Block = new[] { ("<#", "#>") } };
        private static readonly Style Sql = new Style { Line = new[] { "--" }, Block = new[] { ("/*", "*/") } };
        private static readonly Style Xml = new Style { Block = new[] { ("<!--", "-->") }, Strings = false };
        private static readonly Style Ini = new Style { LineStart = new[] { ";", "#" }, Strings = false };
        private static readonly Style Props = new Style { LineStart = new[] { "#", "!" }, Strings = false };
        private static readonly Style HashLine = new Style { LineStart = new[] { "#" }, Strings = false };
        private static readonly Style Bat = new Style { LineStart = new[] { "::" }, Rem = true, Strings = false };

        private static readonly Dictionary<string, Style> ByExt = new Dictionary<string, Style>(StringComparer.OrdinalIgnoreCase);

        private static void Map(Style st, params string[] exts) { foreach (var e in exts) ByExt["." + e] = st; }

        static Comments()
        {
            Map(C, "cs", "java", "kt", "kts", "js", "mjs", "cjs", "ts", "jsx", "tsx", "c", "cpp", "cc", "h", "hpp",
                "gradle", "json", "jsonc", "swift", "go", "rs", "dart", "scss", "less", "php");
            Map(Css, "css");
            Map(Hash, "py", "sh", "bash", "yaml", "yml", "toml", "rb", "pl", "r");
            Map(Ps, "ps1", "psm1", "psd1");
            Map(Sql, "sql");
            Map(Xml, "xml", "config", "csproj", "props", "targets", "xaml", "html", "htm", "svg", "xsd", "xsl", "resx", "plist");
            Map(Ini, "ini", "inf", "cfg", "conf", "editorconfig");
            Map(Props, "properties");
            Map(HashLine, "gitignore", "gitattributes", "env");
            Map(Bat, "bat", "cmd");
        }

        private static readonly Dictionary<Style, IHighlightingDefinition> defs = new Dictionary<Style, IHighlightingDefinition>();

        /// <summary>Färbung für den Dateinamen, null = keine (z. B. .txt, Notizen).</summary>
        public static IHighlightingDefinition For(string fileName)
        {
            if (string.IsNullOrEmpty(fileName)) return null;
            string ext = System.IO.Path.GetExtension(fileName);
            if (string.IsNullOrEmpty(ext) && fileName.StartsWith(".")) ext = fileName; // ".gitignore", ".env"
            if (!ByExt.TryGetValue(ext, out var st)) return null;
            if (!defs.TryGetValue(st, out var d)) defs[st] = d = Build(st);
            return d;
        }

        private static IHighlightingDefinition Build(Style st)
        {
            var gray = new HighlightingColor { Name = "Comment", Foreground = new SimpleHighlightingBrush(Gray) };
            var main = new HighlightingRuleSet();
            HighlightingSpan Span(string start, string end, HighlightingColor color, HighlightingRuleSet inner = null) =>
                new HighlightingSpan
                {
                    StartExpression = new Regex(start, RegexOptions.CultureInvariant),
                    EndExpression = new Regex(end, RegexOptions.CultureInvariant),
                    SpanColor = color, StartColor = color, EndColor = color,
                    RuleSet = inner ?? new HighlightingRuleSet()
                };

            if (st.Strings)
            {
                var esc = new HighlightingRuleSet();
                esc.Spans.Add(Span(@"\\", ".|$", null));
                main.Spans.Add(Span("\"", "\"|$", null, esc));
                main.Spans.Add(Span(@"(?<![\p{L}\p{N}])'", "'|$", null, esc));
                if (st == C) main.Spans.Add(Span("`", "`|$", null, esc));
            }
            foreach (var (a, b) in st.Block) main.Spans.Add(Span(Regex.Escape(a), Regex.Escape(b), gray));
            foreach (var t in st.Line) main.Spans.Add(Span(Regex.Escape(t), "$", gray));
            foreach (var t in st.HashLike) main.Spans.Add(Span(@"(?<=^|\s)" + Regex.Escape(t), "$", gray));
            foreach (var t in st.LineStart) main.Spans.Add(Span(@"^\s*" + Regex.Escape(t), "$", gray));
            if (st.Rem) main.Spans.Add(Span(@"(?i)^\s*@?rem(?=\s|$)", "$", gray));
            return new Definition(main, gray);
        }

        private class Definition : IHighlightingDefinition
        {
            private readonly HighlightingColor color;
            public Definition(HighlightingRuleSet main, HighlightingColor color) { MainRuleSet = main; this.color = color; }
            public string Name => "Kommentare";
            public HighlightingRuleSet MainRuleSet { get; }
            public HighlightingRuleSet GetNamedRuleSet(string name) => null;
            public HighlightingColor GetNamedColor(string name) => name == color.Name ? color : null;
            public IEnumerable<HighlightingColor> NamedHighlightingColors => new[] { color };
            public IDictionary<string, string> Properties { get; } = new Dictionary<string, string>();
        }
    }
}
